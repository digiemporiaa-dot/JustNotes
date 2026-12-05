import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { AppError } from "../errors.js";
import type { RealtimeHub } from "../realtime/hub.js";
import { WEAPONS, type GameService, type HitPart, type Weapon } from "../games/service.js";

/** Close codes (docs/14-api-contracts.md §10). */
export const WS_CLOSE = { tokenExpired: 4401, sessionEnded: 4403, policy: 1008 } as const;

export interface RealtimeOptions {
  auth: AuthService;
  hub: RealtimeHub;
  /** How often an open socket re-checks its session (revocation, logout, disabled account). */
  recheckMs?: number;
  pingMs?: number;
  /** Arrow Duel (D-33): the app's game frames are passed to it. */
  games?: GameService;
}

/** Frames one socket may send in a second: a game sends about 15 moves and up to 10 shots and hits. */
export const WS_MAX_FRAMES_PER_SECOND = 60;

/**
 * GET /api/v1/ws — one socket per signed-in app, authenticated by the Bearer header on the upgrade
 * request (never a token in the URL). Server → app: "something changed" signals with IDs, and the other player's
 * game frames. App → server: WebSocket pongs and, during Arrow Duel, its own game frames (game.move, game.fire,
 * game.hit; docs/14 §10). Anything else, and any frame that does not fit, is ignored; floods close the socket.
 */
export async function realtimeRoutes(app: FastifyInstance, opts: RealtimeOptions) {
  const { auth, hub } = opts;
  const recheckMs = opts.recheckMs ?? 60_000;
  const pingMs = opts.pingMs ?? 25_000;

  app.get("/ws", { websocket: true, onRequest: requireUser(auth), config: { rateLimit: { max: 30, timeWindow: 60_000 } } }, (socket, request) => {
    const { user, session } = authOf(request);
    const token = (request.headers.authorization ?? "").slice("Bearer ".length);
    hub.add(user.id, socket);

    // Dead connections (phone asleep, network gone) are dropped when a ping goes unanswered.
    let alive = true;
    socket.on("pong", () => {
      alive = true;
    });
    const ping = setInterval(() => {
      if (!alive) return socket.terminate();
      alive = false;
      socket.ping();
    }, pingMs);

    // The access token's lifetime bounds the socket; the app reconnects with a fresh one.
    const expiry = setTimeout(() => socket.close(WS_CLOSE.tokenExpired, "token expired"), Math.max(0, session.accessExpiresAt.getTime() - Date.now()));
    const recheck = setInterval(() => {
      auth.authenticate(token).catch((err: unknown) => {
        const expired = err instanceof AppError && err.code === "TOKEN_EXPIRED";
        socket.close(expired ? WS_CLOSE.tokenExpired : WS_CLOSE.sessionEnded, expired ? "token expired" : "session ended");
      });
    }, recheckMs);

    let windowStart = Date.now();
    let frames = 0;
    socket.on("message", (raw: Buffer, isBinary: boolean) => {
      const now = Date.now();
      if (now - windowStart >= 1000) {
        windowStart = now;
        frames = 0;
      }
      if (++frames > WS_MAX_FRAMES_PER_SECOND) return socket.close(WS_CLOSE.policy, "too many messages");
      if (!isBinary && opts.games) gameFrame(opts.games, user.id, raw.toString("utf8"));
    });

    socket.on("close", () => {
      clearInterval(ping);
      clearInterval(recheck);
      clearTimeout(expiry);
      hub.remove(user.id, socket);
    });
    socket.send(JSON.stringify({ type: "ready", data: {} }));
  });
}

const PARTS: readonly HitPart[] = ["head", "body", "legs"];
const num = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v);
const seqOf = (v: unknown): v is number => Number.isInteger(v) && (v as number) >= 1 && (v as number) <= 1_000_000;

/** One game frame from the app; a frame that does not fit, or that the game refuses, is dropped without an answer. */
export function gameFrame(games: GameService, userId: string, text: string) {
  if (text.length > 512) return;
  let frame: unknown;
  try {
    frame = JSON.parse(text);
  } catch {
    return;
  }
  if (typeof frame !== "object" || frame === null) return;
  const { type, data } = frame as { type?: unknown; data?: unknown };
  if (typeof data !== "object" || data === null) return;
  const d = data as Record<string, unknown>;
  if (typeof d.gameId !== "string" || d.gameId.length > 64) return;
  try {
    if (type === "game.move") {
      if (!num(d.x) || !num(d.y) || !num(d.vx) || !num(d.vy) || !num(d.aim) || !Number.isInteger(d.f)) return;
      games.move(userId, d.gameId, { x: d.x, y: d.y, vx: d.vx, vy: d.vy, aim: d.aim, f: d.f as number });
    } else if (type === "game.fire") {
      if (!seqOf(d.seq) || !num(d.x) || !num(d.y) || !num(d.angle) || typeof d.weapon !== "string" || !Object.hasOwn(WEAPONS, d.weapon)) return;
      games.fire(userId, d.gameId, { seq: d.seq, x: d.x, y: d.y, angle: d.angle, weapon: d.weapon as Weapon });
    } else if (type === "game.hit") {
      if (!seqOf(d.seq) || !PARTS.includes(d.part as HitPart)) return;
      games.hit(userId, d.gameId, { seq: d.seq, part: d.part as HitPart });
    }
  } catch {
    // A game that ended, a shot too soon, a stale hit: nothing to tell the phone, which follows game.changed.
  }
}
