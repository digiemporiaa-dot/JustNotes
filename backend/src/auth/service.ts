import type { PrismaClient, Prisma, Session, User } from "../generated/prisma/client.js";
import { AppError, appError } from "../errors.js";
import { audit } from "./audit.js";
import {
  checkPasswordStrength,
  generateTemporaryPassword,
  PasswordHasher,
  USER_PASSWORD_MIN,
} from "./passwords.js";
import { generateToken, hashToken } from "./tokens.js";

const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;

/** Session policy (docs/04-accounts-and-authentication.md §4). */
export const SESSION_POLICY = {
  accessTtlMs: 15 * MINUTE,
  // Owner decision D-28 (2026-11-19): stay signed in like Instagram or Snapchat; only signing in on another
  // phone, a password reset, a disabled account or a year without opening the app ends a session.
  idleTtlMs: 365 * DAY,
  absoluteTtlMs: 10 * 365 * DAY,
  /** last_used_at / last_seen_at are written at most this often. */
  touchIntervalMs: MINUTE,
  /**
   * Refresh-token reuse detection (owner 2026-12-02 and again 2026-12-23, narrows D-28). The previous refresh token is still
   * renewed while the phone has not used the new tokens (a lost or unsaved answer), and for this long after a rotation
   * (requests already on their way). After that, with the new tokens in use, the previous one showing up again means two
   * devices hold this session: it is ended for both.
   */
  reuseGraceMs: 2 * MINUTE,
};

/** Account login backoff: free attempts, then 1, 2, 4 … minutes, capped (docs/04 §5). */
export const THROTTLE_POLICY = { freeAttempts: 5, baseDelayMs: MINUTE, maxDelayMs: 30 * MINUTE };

export function throttleDelayMs(failedCount: number): number {
  if (failedCount < THROTTLE_POLICY.freeAttempts) return 0;
  const exp = failedCount - THROTTLE_POLICY.freeAttempts;
  return Math.min(THROTTLE_POLICY.baseDelayMs * 2 ** Math.min(exp, 20), THROTTLE_POLICY.maxDelayMs);
}

/** Most app users that can exist (decision D-21; the database CHECK on users.slot agrees). */
export const MAX_USERS = 10;

export interface TokenPair {
  accessToken: string;
  accessExpiresAt: Date;
  refreshToken: string;
}

export interface LoginResult extends TokenPair {
  user: { id: string; username: string; mustChangePassword: boolean };
}

export interface AuthContext {
  user: User;
  session: Session;
}

export interface RequestMeta {
  ip: string | null;
  deviceModel?: string | undefined;
  appVersionCode?: number | undefined;
}

export type RevokeReason =
  | "logout"
  | "new_login"
  | "password_change"
  | "admin_reset"
  | "admin_revoke"
  | "refresh_reuse"
  | "disabled"
  | "expired";

export function normalizeUsername(raw: string): string {
  return raw.trim().toLowerCase();
}

export const USERNAME_PATTERN = /^[a-z0-9._-]{3,32}$/;

/**
 * Small bounded in-memory backoff for usernames that do not exist, so throttling behaves the same
 * whether or not an account exists. Existing accounts use the persisted counters on `users`.
 */
class UnknownUserThrottle {
  private readonly failures = new Map<string, { count: number; until: number }>();
  constructor(private readonly maxEntries = 1000) {}

  blockedUntil(username: string, now: number): number | null {
    const e = this.failures.get(username);
    return e && e.until > now ? e.until : null;
  }

  recordFailure(username: string, now: number) {
    const e = this.failures.get(username) ?? { count: 0, until: 0 };
    e.count += 1;
    e.until = now + throttleDelayMs(e.count);
    this.failures.delete(username);
    this.failures.set(username, e);
    if (this.failures.size > this.maxEntries) {
      const oldest = this.failures.keys().next().value;
      if (oldest !== undefined) this.failures.delete(oldest);
    }
  }
}

export class AuthService {
  private readonly unknownThrottle = new UnknownUserThrottle();

  constructor(
    private readonly prisma: PrismaClient,
    private readonly hasher: PasswordHasher,
    private readonly now: () => Date = () => new Date(),
  ) {}

  // ---------------------------------------------------------------------------------------------
  // App user authentication
  // ---------------------------------------------------------------------------------------------

  async login(rawUsername: string, password: string, meta: RequestMeta): Promise<LoginResult> {
    const username = normalizeUsername(rawUsername);
    const now = this.now();
    const user = await this.prisma.user.findUnique({ where: { username } });

    if (!user) {
      const blocked = this.unknownThrottle.blockedUntil(username, now.getTime());
      if (blocked) throw this.throttled(blocked - now.getTime());
      await this.hasher.verifyDummy(password);
      this.unknownThrottle.recordFailure(username, now.getTime());
      await audit(this.prisma, { actorType: "system", action: "auth.login_failed", ip: meta.ip, metadata: { reason: "unknown_user" } });
      throw appError(401, "INVALID_CREDENTIALS");
    }

    if (user.throttledUntil && user.throttledUntil > now) {
      await audit(this.prisma, { actorType: "system", action: "auth.account_throttled", targetType: "user", targetId: user.id, ip: meta.ip });
      throw this.throttled(user.throttledUntil.getTime() - now.getTime());
    }

    if (!(await this.hasher.verify(user.passwordHash, password))) {
      // Counted by the database, so several wrong tries at the same moment all count.
      const { failedLoginCount: failed } = await this.prisma.user.update({ where: { id: user.id }, data: { failedLoginCount: { increment: 1 } }, select: { failedLoginCount: true } });
      const delay = throttleDelayMs(failed);
      if (delay > 0) await this.prisma.user.update({ where: { id: user.id }, data: { throttledUntil: new Date(now.getTime() + delay) } });
      await audit(this.prisma, { actorType: "system", action: "auth.login_failed", targetType: "user", targetId: user.id, ip: meta.ip, metadata: { reason: "wrong_password", failedCount: failed } });
      throw appError(401, "INVALID_CREDENTIALS");
    }

    // Only reveal the disabled state to someone who knows the password.
    if (user.status !== "active") {
      await audit(this.prisma, { actorType: "user", actorId: user.id, action: "auth.login_refused_disabled", ip: meta.ip });
      throw appError(403, "ACCOUNT_DISABLED");
    }

    const rehash = this.hasher.needsRehash(user.passwordHash) ? await this.hasher.hash(password) : null;
    const tokens = this.newTokens(now);

    await this.prisma.$transaction(async (tx) => {
      // Only while it is still the password that was checked: a reset, a change or a deletion in between wins.
      const { count } = await tx.user.updateMany({
        where: { id: user.id, passwordHash: user.passwordHash, status: "active" },
        data: { failedLoginCount: 0, throttledUntil: null, lastSeenAt: now, ...(rehash ? { passwordHash: rehash } : {}) },
      });
      if (count !== 1) throw appError(401, "INVALID_CREDENTIALS");
      // One active session per user (decision D-04, proposed): a new login ends the others.
      await this.revokeUserSessionsTx(tx, user.id, "new_login", now);
      await tx.session.create({
        data: {
          userId: user.id,
          ...this.tokenColumns(tokens, now),
          restricted: user.mustChangePassword,
          deviceModel: meta.deviceModel ?? null,
          appVersionCode: meta.appVersionCode ?? null,
          createdAt: now,
          lastUsedAt: now,
        },
      });
      await audit(tx, { actorType: "user", actorId: user.id, action: "auth.login_succeeded", ip: meta.ip });
    });

    return {
      ...tokens,
      user: { id: user.id, username: user.username, mustChangePassword: user.mustChangePassword },
    };
  }

  /** Resolves an access token to its session and user, or throws the matching 401/403. */
  async authenticate(accessToken: string): Promise<AuthContext> {
    const now = this.now();
    const session = await this.prisma.session.findUnique({
      where: { accessTokenHash: hashToken(accessToken) },
      include: { user: true },
    });
    // An unknown access token is usually one the phone just replaced (a refresh by another request or the
    // live connection): "expired" sends the phone to refresh, and the refresh decides whether the session
    // is really over. Answering "revoked" here logged users out for nothing (D-28).
    if (!session) throw appError(401, "TOKEN_EXPIRED");
    if (session.revokedAt) throw appError(401, "SESSION_REVOKED");
    if (session.idleExpiresAt <= now || session.absoluteExpiresAt <= now) {
      await this.revokeSession(session.id, "expired", now);
      throw appError(401, "SESSION_REVOKED");
    }
    if (session.accessExpiresAt <= now) throw appError(401, "TOKEN_EXPIRED");
    if (session.user.status !== "active") {
      await this.revokeUserSessions(session.userId, "disabled");
      throw appError(403, "ACCOUNT_DISABLED");
    }

    // The phone has the tokens of its latest refresh: from now on the older refresh token is a copy.
    if (!session.refreshConfirmed) {
      await this.prisma.session.update({ where: { id: session.id }, data: { refreshConfirmed: true } });
    }
    if (now.getTime() - session.lastUsedAt.getTime() >= SESSION_POLICY.touchIntervalMs) {
      await this.prisma.$transaction([
        this.prisma.session.update({ where: { id: session.id }, data: { lastUsedAt: now } }),
        this.prisma.user.update({ where: { id: session.userId }, data: { lastSeenAt: now } }),
      ]);
    }
    const { user, ...rest } = session;
    return { user, session: rest };
  }

  async refresh(refreshToken: string, meta: RequestMeta, attempt = 0): Promise<LoginResult> {
    const now = this.now();
    const hash = hashToken(refreshToken);
    const session = await this.prisma.session.findUnique({ where: { refreshTokenHash: hash }, include: { user: true } });

    if (!session) {
      // The token the phone held before its latest refresh: the answer to that refresh never reached it, it
      // was not saved (app closed), or two requests refreshed at once. Renewed rather than ending the session
      // (D-28: no logouts the user did not ask for), unless the new tokens are already in use (below).
      const previous = await this.prisma.session.findFirst({ where: { previousRefreshTokenHash: hash, revokedAt: null }, include: { user: true } });
      if (!previous) throw appError(401, "SESSION_REVOKED");
      await this.checkUsable(previous, now);
      // The new tokens are in use, and not just now: someone else holds a copy of this session. End it, so the thief is out
      // and the real person simply signs in again.
      const rotatedAt = previous.accessExpiresAt.getTime() - SESSION_POLICY.accessTtlMs;
      if (previous.refreshConfirmed && now.getTime() - rotatedAt > SESSION_POLICY.reuseGraceMs) {
        await this.revokeSession(previous.id, "refresh_reuse", now);
        await audit(this.prisma, { actorType: "system", action: "auth.refresh_reuse_detected", targetType: "user", targetId: previous.userId, ip: meta.ip });
        throw appError(401, "SESSION_REVOKED");
      }
      const renewed = this.newTokens(now);
      const ok = await this.prisma.session.updateMany({
        where: { id: previous.id, previousRefreshTokenHash: hash, revokedAt: null },
        data: { ...this.tokenColumns(renewed, now, this.absoluteFor(previous)), refreshConfirmed: false, lastUsedAt: now },
      });
      if (ok.count !== 1) {
        if (attempt < 2) return this.refresh(refreshToken, meta, attempt + 1);
        throw appError(401, "SESSION_REVOKED");
      }
      return { ...renewed, user: { id: previous.user.id, username: previous.user.username, mustChangePassword: previous.user.mustChangePassword } };
    }
    await this.checkUsable(session, now);

    const tokens = this.newTokens(now);
    // Compare-and-swap on the old hash: of two concurrent refreshes with one token, one rotates and the
    // other is renewed from the previous token (above).
    const updated = await this.prisma.session.updateMany({
      where: { id: session.id, refreshTokenHash: hash, revokedAt: null },
      data: {
        ...this.tokenColumns(tokens, now, this.absoluteFor(session)),
        previousRefreshTokenHash: hash,
        refreshConfirmed: false,
        lastUsedAt: now,
        ...(meta.appVersionCode !== undefined ? { appVersionCode: meta.appVersionCode } : {}),
      },
    });
    if (updated.count !== 1) {
      if (attempt < 2) return this.refresh(refreshToken, meta, attempt + 1);
      throw appError(401, "SESSION_REVOKED");
    }

    return {
      ...tokens,
      user: { id: session.user.id, username: session.user.username, mustChangePassword: session.user.mustChangePassword },
    };
  }

  /** Throws when a found session may not be refreshed: revoked, expired, or its account disabled. */
  private async checkUsable(session: { id: string; userId: string; revokedAt: Date | null; idleExpiresAt: Date; absoluteExpiresAt: Date; user: { status: string } }, now: Date) {
    if (session.revokedAt) throw appError(401, "SESSION_REVOKED");
    if (session.idleExpiresAt <= now || session.absoluteExpiresAt <= now) {
      await this.revokeSession(session.id, "expired", now);
      throw appError(401, "SESSION_REVOKED");
    }
    if (session.user.status !== "active") {
      await this.revokeUserSessions(session.userId, "disabled");
      throw appError(403, "ACCOUNT_DISABLED");
    }
  }

  /** Sessions from before D-28 had a 90-day limit; a refresh moves it to the current policy. */
  private absoluteFor(session: { createdAt: Date; absoluteExpiresAt: Date }): Date {
    const policy = session.createdAt.getTime() + SESSION_POLICY.absoluteTtlMs;
    return new Date(Math.max(policy, session.absoluteExpiresAt.getTime()));
  }


  async logout(ctx: AuthContext, meta: RequestMeta): Promise<void> {
    await this.revokeSession(ctx.session.id, "logout", this.now());
    await audit(this.prisma, { actorType: "user", actorId: ctx.user.id, action: "auth.logout", ip: meta.ip });
  }

  /** Changes the caller's password; ends all their other sessions and rotates the current one. */
  async changePassword(ctx: AuthContext, currentPassword: string, newPassword: string, meta: RequestMeta): Promise<LoginResult> {
    if (!(await this.hasher.verify(ctx.user.passwordHash, currentPassword))) {
      await audit(this.prisma, { actorType: "user", actorId: ctx.user.id, action: "user.password_change_failed", ip: meta.ip });
      throw appError(401, "INVALID_CREDENTIALS");
    }
    const problem = checkPasswordStrength(newPassword, USER_PASSWORD_MIN);
    if (problem || newPassword === currentPassword) {
      throw appError(422, "WEAK_PASSWORD", [{ path: "body/newPassword", rule: problem ?? "same_as_current" }]);
    }

    const now = this.now();
    const hash = await this.hasher.hash(newPassword);
    const tokens = this.newTokens(now);
    await this.prisma.$transaction(async (tx) => {
      // As in login: an administrator's reset in between wins over a change made with the old password.
      const { count } = await tx.user.updateMany({
        where: { id: ctx.user.id, passwordHash: ctx.user.passwordHash },
        data: { passwordHash: hash, passwordChangedAt: now, mustChangePassword: false },
      });
      if (count !== 1) throw appError(401, "SESSION_REVOKED");
      await tx.session.updateMany({
        where: { userId: ctx.user.id, revokedAt: null, id: { not: ctx.session.id } },
        data: { revokedAt: now, revokeReason: "password_change", fcmToken: null },
      });
      await tx.session.update({
        where: { id: ctx.session.id },
        data: { ...this.tokenColumns(tokens, now, ctx.session.absoluteExpiresAt), restricted: false, previousRefreshTokenHash: null },
      });
      await audit(tx, { actorType: "user", actorId: ctx.user.id, action: "user.password_changed", ip: meta.ip });
    });

    return { ...tokens, user: { id: ctx.user.id, username: ctx.user.username, mustChangePassword: false } };
  }

  // ---------------------------------------------------------------------------------------------
  // Administration (called from the Admin Console and the server CLI)
  // ---------------------------------------------------------------------------------------------

  /** Creates an app user (at most MAX_USERS) with a temporary password that must be changed at first login. */
  async createUser(rawUsername: string, actor: { type: "admin" | "system"; id: string | null }): Promise<{ user: User; temporaryPassword: string }> {
    const username = normalizeUsername(rawUsername);
    if (!USERNAME_PATTERN.test(username)) {
      throw appError(400, "VALIDATION_FAILED", [{ path: "body/username", rule: "pattern" }]);
    }
    const temporaryPassword = generateTemporaryPassword();
    const passwordHash = await this.hasher.hash(temporaryPassword);
    const now = this.now();

    const user = await this.prisma.$transaction(async (tx) => {
      const existing = await tx.user.findMany({ select: { slot: true, username: true } });
      if (existing.some((u) => u.username === username)) throw new AppError(409, "CONFLICT", "That username is already taken.");
      const free = Array.from({ length: MAX_USERS }, (_, i) => i + 1).find((slot) => !existing.some((u) => u.slot === slot));
      if (free === undefined) throw new AppError(409, "CONFLICT", `All ${MAX_USERS} user accounts already exist.`);
      const created = await tx.user.create({
        data: { slot: free, username, passwordHash, passwordChangedAt: now, mustChangePassword: true },
      });
      await audit(tx, { actorType: actor.type, actorId: actor.id, action: "admin.user_created", targetType: "user", targetId: created.id });
      return created;
    });
    return { user, temporaryPassword };
  }

  /** Sets a new temporary password and ends every session of that user. */
  async resetPassword(userId: string, actor: { type: "admin" | "system"; id: string | null }): Promise<string> {
    const temporaryPassword = generateTemporaryPassword();
    const passwordHash = await this.hasher.hash(temporaryPassword);
    const now = this.now();
    await this.prisma.$transaction(async (tx) => {
      const user = await tx.user.findUnique({ where: { id: userId } });
      if (!user) throw appError(404, "NOT_FOUND");
      await tx.user.update({
        where: { id: userId },
        data: { passwordHash, passwordChangedAt: now, mustChangePassword: true, failedLoginCount: 0, throttledUntil: null },
      });
      await this.revokeUserSessionsTx(tx, userId, "admin_reset", now);
      await audit(tx, { actorType: actor.type, actorId: actor.id, action: "admin.user_password_reset", targetType: "user", targetId: userId });
    });
    return temporaryPassword;
  }

  async setUserStatus(userId: string, status: "active" | "disabled", actor: { type: "admin" | "system"; id: string | null }) {
    const now = this.now();
    await this.prisma.$transaction(async (tx) => {
      const user = await tx.user.findUnique({ where: { id: userId } });
      if (!user) throw appError(404, "NOT_FOUND");
      await tx.user.update({ where: { id: userId }, data: { status } });
      if (status === "disabled") await this.revokeUserSessionsTx(tx, userId, "disabled", now);
      await audit(tx, {
        actorType: actor.type,
        actorId: actor.id,
        action: status === "disabled" ? "admin.user_disabled" : "admin.user_enabled",
        targetType: "user",
        targetId: userId,
      });
    });
  }

  async revokeUserSessions(userId: string, reason: RevokeReason, actor?: { type: "admin" | "system"; id: string | null }) {
    const now = this.now();
    await this.prisma.$transaction(async (tx) => {
      await this.revokeUserSessionsTx(tx, userId, reason, now);
      if (actor) {
        await audit(tx, { actorType: actor.type, actorId: actor.id, action: "admin.user_sessions_revoked", targetType: "user", targetId: userId });
      }
    });
  }

  async revokeSession(sessionId: string, reason: RevokeReason, now = this.now()) {
    await this.prisma.session.updateMany({
      where: { id: sessionId, revokedAt: null },
      data: { revokedAt: now, revokeReason: reason, fcmToken: null },
    });
  }

  // ---------------------------------------------------------------------------------------------

  private async revokeUserSessionsTx(tx: Prisma.TransactionClient, userId: string, reason: RevokeReason, now: Date) {
    await tx.session.updateMany({
      where: { userId, revokedAt: null },
      data: { revokedAt: now, revokeReason: reason, fcmToken: null },
    });
  }

  private newTokens(now: Date): TokenPair {
    return {
      accessToken: generateToken("vca_"),
      accessExpiresAt: new Date(now.getTime() + SESSION_POLICY.accessTtlMs),
      refreshToken: generateToken("vcr_"),
    };
  }

  private tokenColumns(tokens: TokenPair, now: Date, absoluteExpiresAt?: Date) {
    return {
      accessTokenHash: hashToken(tokens.accessToken),
      accessExpiresAt: tokens.accessExpiresAt,
      refreshTokenHash: hashToken(tokens.refreshToken),
      idleExpiresAt: new Date(now.getTime() + SESSION_POLICY.idleTtlMs),
      absoluteExpiresAt: absoluteExpiresAt ?? new Date(now.getTime() + SESSION_POLICY.absoluteTtlMs),
    };
  }

  private throttled(remainingMs: number): AppError {
    return new AppError(429, "RATE_LIMITED", "Too many attempts. Try again later.", undefined, Math.max(1, Math.ceil(remainingMs / 1000)));
  }
}
