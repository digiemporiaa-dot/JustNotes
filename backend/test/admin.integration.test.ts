import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance, LightMyRequestResponse } from "fastify";
import { buildAdminApp } from "../src/admin/app.js";
import { AiService } from "../src/ai/service.js";
import { AdminService } from "../src/admin/service.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { generateTotpSecret, totpCode, totpStep } from "../src/auth/totp.js";
import { PrismaDatabase } from "../src/db/database.js";
import { RealtimeHub } from "../src/realtime/hub.js";
import { defaultSettings, SettingsService } from "../src/settings/service.js";
import { LOCATION_CONSENT_VERSION, LocationService } from "../src/location/service.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const ADMIN_PASSWORD = "a long admin passphrase 2026";

describe.skipIf(!TEST_DB_URL)("Admin Console (PostgreSQL)", () => {
  const backupStatusFile = join(mkdtempSync(join(tmpdir(), "vc-admin-")), "last-success");
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x", BACKUP_STATUS_FILE: backupStatusFile });
  let database: PrismaDatabase;
  let adminService: AdminService;
  let auth: AuthService;
  let app: FastifyInstance;
  let secret: Buffer;
  // Each login needs an unused TOTP step, so tests move a fake clock forward.
  let nowMs = Date.UTC(2026, 9, 24, 12, 0, 0);

  beforeAll(async () => {
    database = new PrismaDatabase(config, "prisma/migrations");
    const hasher = new PasswordHasher({ memoryCost: 1024, timeCost: 1 });
    const clock = () => new Date(nowMs);
    auth = new AuthService(database.prisma, hasher, clock);
    adminService = new AdminService(database.prisma, hasher, config.ADMIN_TOTP_ENC_KEY!, clock);
    const media = {
      publicUrl: "wss://rtc.example.test",
      createRoom: async () => {},
      deleteRoom: async () => {},
      joinToken: async () => "jwt",
      verifyWebhook: async () => ({ event: "none" }),
      ping: async () => {},
    };
    app = buildAdminApp({ config, prisma: database.prisma, database, auth, admin: adminService, media, pushEnabled: true, realtime: new RealtimeHub(),
      settings: new SettingsService(database.prisma, defaultSettings(45), 0),
      location: new LocationService(database.prisma),
      ai: new AiService(database.prisma, config.ADMIN_TOTP_ENC_KEY!, async () => ({ summary: "", tips: [] }), () => {}, true),
      logger: false });
    await app.ready();
  });

  afterAll(async () => {
    await app.close();
    await database.close();
  });

  beforeEach(async () => {
    await resetDatabase(database.prisma);
    nowMs += 120_000;
  });

  async function createAdmin() {
    secret = generateTotpSecret();
    await adminService.createAdmin("Root", ADMIN_PASSWORD, secret);
  }

  const code = () => totpCode(secret, totpStep(nowMs));

  async function loginCookie(): Promise<{ cookie: string; csrf: string }> {
    nowMs += 60_000;
    const res = await app.inject({
      method: "POST",
      url: "/admin/login",
      payload: { username: "root", password: ADMIN_PASSWORD, totp: code() },
    });
    expect(res.statusCode).toBe(303);
    const setCookie = String(res.headers["set-cookie"]);
    const cookie = setCookie.split(";")[0]!;
    const users = await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } });
    const csrf = /name="csrf" value="([^"]+)"/.exec(users.body)![1]!;
    return { cookie, csrf };
  }

  const post = (url: string, cookie: string, payload: Record<string, string>) =>
    app.inject({ method: "POST", url, headers: { cookie }, payload });

  const temporaryPasswordIn = (res: LightMyRequestResponse) => /<code class="secret">([^<]+)<\/code>/.exec(res.body)?.[1];

  it("shows setup instructions, not a registration form, before an admin exists", async () => {
    const res = await app.inject({ method: "GET", url: "/admin/login" });
    expect(res.body).toContain("admin:create");
    expect(res.body).not.toContain("<form");
  });

  it("answers a bare 404 to anything that came through a reverse proxy, even with a valid session", async () => {
    await createAdmin();
    const { cookie } = await loginCookie();
    for (const header of ["x-forwarded-for", "x-forwarded-host", "x-forwarded-proto", "x-real-ip", "forwarded"]) {
      for (const url of ["/admin/login", "/admin/users", "/healthz"]) {
        const res = await app.inject({ method: "GET", url, headers: { cookie, [header]: "203.0.113.7" } });
        expect(res.statusCode, `${header} ${url}`).toBe(404);
        expect(res.body).toBe("Not found");
        expect(res.body).not.toContain("Admin");
      }
    }
    const login = await app.inject({ method: "POST", url: "/admin/login", headers: { "x-forwarded-for": "203.0.113.7" }, payload: { username: "root", password: ADMIN_PASSWORD, totp: code() } });
    expect(login.statusCode).toBe(404);
    expect(login.headers["set-cookie"]).toBeUndefined();
    // Through the tunnel (no proxy headers) it still works.
    expect((await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } })).statusCode).toBe(200);
  });

  it("refuses other containers on the proxy network (TRUST_PROXY ranges) but not the tunnel", async () => {
    const guarded = buildAdminApp({ config: { ...config, TRUST_PROXY: ["10.0.1.0/24"] }, prisma: database.prisma, database, auth, admin: adminService,
      media: null, pushEnabled: false, realtime: new RealtimeHub(), settings: new SettingsService(database.prisma, defaultSettings(45), 0),
      location: new LocationService(database.prisma), logger: false });
    await guarded.ready();
    try {
      const container = await guarded.inject({ method: "GET", url: "/admin/login", remoteAddress: "10.0.1.9" });
      expect(container.statusCode).toBe(404);
      expect(container.body).toBe("Not found");
      for (const tunnel of ["127.0.0.1", "10.0.1.1", "172.18.0.1"]) {
        expect((await guarded.inject({ method: "GET", url: "/admin/login", remoteAddress: tunnel })).statusCode, tunnel).toBe(200);
      }
    } finally {
      await guarded.close();
    }
  });

  it("allows exactly one administrator", async () => {
    await createAdmin();
    await expect(adminService.createAdmin("other", ADMIN_PASSWORD, generateTotpSecret())).rejects.toThrow(/already exists/);
  });

  it("requires password and a fresh TOTP code, and sets a hardened cookie", async () => {
    await createAdmin();
    const wrongCode = await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: ADMIN_PASSWORD, totp: "000000" } });
    expect(wrongCode.statusCode).toBe(401);

    const usedCode = code();
    const ok = await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: ADMIN_PASSWORD, totp: usedCode } });
    expect(ok.statusCode).toBe(303);
    const setCookie = String(ok.headers["set-cookie"]);
    expect(setCookie).toMatch(/HttpOnly/);
    expect(setCookie).toMatch(/Secure/);
    expect(setCookie).toMatch(/SameSite=Strict/);
    expect(ok.headers["content-security-policy"]).toContain("default-src 'none'");

    const replay = await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: ADMIN_PASSWORD, totp: usedCode } });
    expect(replay.statusCode).toBe(401);
  });

  it("throttles the admin login after five failures", async () => {
    await createAdmin();
    for (let i = 0; i < 5; i++) {
      await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: "wrong password here", totp: "123456" } });
    }
    const res = await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: ADMIN_PASSWORD, totp: code() } });
    expect(res.statusCode).toBe(429);
  });

  it("takes AI keys and never shows them again (D-39)", async () => {
    await createAdmin();
    await database.prisma.aiProvider.deleteMany();
    expect((await app.inject({ method: "GET", url: "/admin/ai" })).statusCode).toBe(303);
    const { cookie, csrf } = await loginCookie();
    const show = async () => (await app.inject({ method: "GET", url: "/admin/ai", headers: { cookie } })).body;
    const key = "sk-admin-0123456789-WXYZ";
    expect((await post("/admin/ai", cookie, { csrf: "forged", provider: "openai", model: "", key })).statusCode).toBe(403);
    expect((await post("/admin/ai", cookie, { csrf, provider: "openai", model: "", key })).statusCode).toBe(303);
    let body = await show();
    expect(body).toContain("ends in WXYZ");
    expect(body).toContain("(in use)");
    expect(body).not.toContain("sk-admin");
    expect((await post("/admin/ai/test", cookie, { csrf, provider: "openai" })).body).toContain("It works.");
    expect((await post("/admin/ai", cookie, { csrf, provider: "gemini", model: "gemini-3.8-flash", key })).statusCode).toBe(303);
    expect((await post("/admin/ai/use", cookie, { csrf, provider: "gemini" })).statusCode).toBe(303);
    // The local AI's switch: a box that is not ticked is not sent.
    const local = { csrf, provider: "local", model: "", key };
    expect((await post("/admin/ai", cookie, { ...local, think: "on" })).statusCode).toBe(303);
    expect(await show()).toMatch(/name="think" value="on" checked/);
    expect((await post("/admin/ai", cookie, { ...local, key: "" })).statusCode).toBe(303);
    expect(await show()).not.toMatch(/name="think" value="on" checked/);
    for (const provider of ["openai", "gemini", "local"]) expect((await post("/admin/ai/remove", cookie, { csrf, provider })).statusCode).toBe(303);
    body = await show();
    expect(body).not.toMatch(/ends in|in use\)/);
  });

  it("redirects unauthenticated requests to login", async () => {
    await createAdmin();
    const res = await app.inject({ method: "GET", url: "/admin/users" });
    expect(res.statusCode).toBe(303);
    expect(res.headers.location).toBe("/admin/login");
  });

  it("rejects state-changing requests without the CSRF token", async () => {
    await createAdmin();
    const { cookie } = await loginCookie();
    const res = await post("/admin/users", cookie, { csrf: "forged", username: "alice" });
    expect(res.statusCode).toBe(403);
    expect(await database.prisma.user.count()).toBe(0);
  });

  it("creates users, shows each temporary password once, and stops at ten (D-21)", async () => {
    await createAdmin();
    const { cookie, csrf } = await loginCookie();
    const first = await post("/admin/users", cookie, { csrf, username: "alice" });
    expect(first.statusCode).toBe(200);
    const temp = temporaryPasswordIn(first);
    expect(temp).toHaveLength(18);
    await post("/admin/users", cookie, { csrf, username: "bob" });
    const partial = await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } });
    expect(partial.body).toContain("Create user (2 of 10)");
    for (let i = 3; i <= 10; i++) expect((await post("/admin/users", cookie, { csrf, username: `user${i}` })).statusCode).toBe(200);

    const list = await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } });
    expect(list.body).toContain("All 10 user accounts exist");
    expect(list.body).not.toContain(temp!);
    expect(list.body).not.toContain("$argon2");

    const eleventh = await post("/admin/users", cookie, { csrf, username: "carol" });
    expect(eleventh.statusCode).toBe(409);
  });

  it("resets a password, revokes sessions, and records audit events", async () => {
    await createAdmin();
    const { cookie, csrf } = await loginCookie();
    const { user, temporaryPassword } = await auth.createUser("alice", { type: "system", id: null });
    await auth.login("alice", temporaryPassword, { ip: null });

    const reset = await post(`/admin/users/${user.id}/reset-password`, cookie, { csrf });
    expect(reset.statusCode).toBe(200);
    const newTemp = temporaryPasswordIn(reset);
    expect(newTemp).toBeTruthy();
    expect(newTemp).not.toBe(temporaryPassword);
    expect(await database.prisma.session.count({ where: { userId: user.id, revokedAt: null } })).toBe(0);

    const disable = await post(`/admin/users/${user.id}/disable`, cookie, { csrf });
    expect(disable.statusCode).toBe(303);
    expect((await database.prisma.user.findUniqueOrThrow({ where: { id: user.id } })).status).toBe("disabled");

    const audit = await app.inject({ method: "GET", url: "/admin/audit", headers: { cookie } });
    for (const action of ["admin.login_succeeded", "admin.user_password_reset", "admin.user_disabled"]) {
      expect(audit.body).toContain(action);
    }
    expect(audit.body).not.toContain(newTemp!);
  });

  it("escapes user-controlled values in HTML", async () => {
    await createAdmin();
    const { cookie } = await loginCookie();
    const { user } = await auth.createUser("alice", { type: "system", id: null });
    await database.prisma.session.create({
      data: {
        userId: user.id,
        accessTokenHash: new Uint8Array(32).fill(1),
        refreshTokenHash: new Uint8Array(32).fill(2),
        accessExpiresAt: new Date(nowMs + 60_000),
        idleExpiresAt: new Date(nowMs + 60_000),
        absoluteExpiresAt: new Date(nowMs + 60_000),
        deviceModel: "<script>alert(1)</script>",
      },
    });
    const res = await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } });
    expect(res.body).not.toContain("<script>alert(1)</script>");
    expect(res.body).toContain("&lt;script&gt;");
  });

  it("shows a user's last points on a map page (OpenStreetMap framed only there) and audits the view", async () => {
    await createAdmin();
    const { cookie } = await loginCookie();
    const { user } = await auth.createUser("alice", { type: "system", id: null });
    const location = new LocationService(database.prisma);
    await location.setSharing(user.id, { enabled: true, consentVersion: LOCATION_CONSENT_VERSION, precision: "precise" });
    await location.report(user.id, { lat: 28.6139, lng: 77.209, accuracyM: 12, capturedAt: new Date().toISOString(), precision: "precise" });

    const res = await app.inject({ method: "GET", url: `/admin/users/${user.id}/location`, headers: { cookie } });
    expect(res.statusCode).toBe(200);
    expect(res.body).toContain("openstreetmap.org/export/embed.html");
    expect(res.body).toContain("28.61390, 77.20900");
    expect(res.headers["content-security-policy"]).toContain("frame-src https://www.openstreetmap.org");
    const users = await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } });
    expect(users.headers["content-security-policy"]).not.toContain("frame-src");
    expect(await database.prisma.auditEvent.count({ where: { action: "admin.location_viewed" } })).toBe(1);
  });

  it("logs out and invalidates the cookie", async () => {
    await createAdmin();
    const { cookie, csrf } = await loginCookie();
    const out = await post("/admin/logout", cookie, { csrf });
    expect(out.statusCode).toBe(303);
    const after = await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } });
    expect(after.headers.location).toBe("/admin/login");
  });

  it("health shows LiveKit, push, live connections and the last backup", async () => {
    await createAdmin();
    const { cookie } = await loginCookie();
    let page = (await app.inject({ method: "GET", url: "/admin/health", headers: { cookie } })).body;
    expect(page).toContain("reachable");
    expect(page).toContain("configured");
    expect(page).toContain("no successful backup reported yet");
    writeFileSync(backupStatusFile, new Date(Date.now() - 2 * 3_600_000).toISOString());
    page = (await app.inject({ method: "GET", url: "/admin/health", headers: { cookie } })).body;
    expect(page).toMatch(/\(2\.0 h ago\)/);
    writeFileSync(backupStatusFile, new Date(Date.now() - 40 * 3_600_000).toISOString());
    page = (await app.inject({ method: "GET", url: "/admin/health", headers: { cookie } })).body;
    expect(page).toContain("OLDER THAN 36 HOURS");
  });

  it("lists recent calls with each phone's quality summary, escaped", async () => {
    await createAdmin();
    const db = database.prisma;
    const a = await db.user.create({ data: { slot: 1, username: "alice", passwordHash: "x", passwordChangedAt: new Date() } });
    const b = await db.user.create({ data: { slot: 2, username: "bob", passwordHash: "x", passwordChangedAt: new Date() } });
    const [ua, ub] = [a.id, b.id].sort();
    const conn = await db.connection.create({ data: { userAId: ua!, userBId: ub! } });
    const call = await db.call.create({
      data: { connectionId: conn.id, callerUserId: a.id, calleeUserId: b.id, kind: "video", livekitRoom: "r1", status: "ended",
        activeAt: new Date(Date.now() - 65_000), endedAt: new Date() },
    });
    await db.callDiagnostic.create({ data: { callId: call.id, userId: a.id, summary: { rttMsAvg: 84, lossPct: 0.4, path: "<script>x</script>" } } });
    const { cookie } = await loginCookie();
    const page = (await app.inject({ method: "GET", url: "/admin/calls", headers: { cookie } })).body;
    expect(page).toContain("alice → bob");
    expect(page).toContain("65 s");
    expect(page).toContain("rttMsAvg=84");
    expect(page).toContain("lossPct=0.4");
    expect(page).not.toContain("<script>x");
    expect(page).toContain("&lt;script&gt;");
  });

  it("ends one app session from the users page", async () => {
    await createAdmin();
    const { temporaryPassword } = await auth.createUser("alice", { type: "system", id: null });
    await auth.login("alice", temporaryPassword, { ip: null });
    const session = await database.prisma.session.findFirstOrThrow();
    const { cookie, csrf } = await loginCookie();
    const page = (await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } })).body;
    expect(page).toContain(`/admin/sessions/${session.id}/revoke`);
    expect((await post(`/admin/sessions/${session.id}/revoke`, cookie, { csrf })).statusCode).toBe(303);
    expect((await database.prisma.session.findUniqueOrThrow({ where: { id: session.id } })).revokedAt).not.toBeNull();
    expect(await database.prisma.auditEvent.count({ where: { action: "admin.session_revoked", targetId: session.id } })).toBe(1);
  });

  it("changes the admin password only with the current password and a fresh code, then ends every admin session", async () => {
    await createAdmin();
    const { cookie, csrf } = await loginCookie();
    nowMs += 60_000;
    const wrong = await post("/admin/account/password", cookie, { csrf, currentPassword: "not it", newPassword: "another long passphrase 99", totp: code() });
    expect(wrong.statusCode).toBe(403);
    nowMs += 60_000;
    const weak = await post("/admin/account/password", cookie, { csrf, currentPassword: ADMIN_PASSWORD, newPassword: "short", totp: code() });
    expect(weak.statusCode).toBe(400);
    nowMs += 60_000;
    const ok = await post("/admin/account/password", cookie, { csrf, currentPassword: ADMIN_PASSWORD, newPassword: "another long passphrase 99", totp: code() });
    expect(ok.statusCode).toBe(200);
    // The old cookie no longer works; the new password does.
    expect((await app.inject({ method: "GET", url: "/admin/users", headers: { cookie } })).headers.location).toBe("/admin/login");
    nowMs += 60_000;
    const relogin = await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: "another long passphrase 99", totp: code() } });
    expect(relogin.statusCode).toBe(303);
    expect(await database.prisma.auditEvent.count({ where: { action: "admin.password_changed" } })).toBe(1);
    expect(await database.prisma.auditEvent.count({ where: { action: "admin.password_change_failed" } })).toBe(1);
  });

  it("edits allow-listed settings with the CSRF token, refusing bad values", async () => {
    await createAdmin();
    const { cookie, csrf } = await loginCookie();
    const page = (await app.inject({ method: "GET", url: "/admin/settings", headers: { cookie } })).body;
    expect(page).toContain("call.ring_timeout_seconds");
    expect(page).toContain('<option selected>720p</option>');

    expect((await post("/admin/settings", cookie, { csrf, key: "call.ring_timeout_seconds", value: "30" })).statusCode).toBe(303);
    expect((await app.inject({ method: "GET", url: "/admin/settings", headers: { cookie } })).body).toContain('value="30"');
    expect((await post("/admin/settings", cookie, { csrf, key: "chat.unread_backstop_hours", value: "48" })).statusCode).toBe(400);
    expect((await post("/admin/settings", cookie, { key: "push.enabled", value: "false" } as Record<string, string>)).statusCode).not.toBe(303);
    expect(await database.prisma.appSetting.count()).toBe(1);
  });
});
