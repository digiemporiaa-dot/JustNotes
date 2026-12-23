import { randomUUID } from "node:crypto";
import rateLimit from "@fastify/rate-limit";
import websocket from "@fastify/websocket";
import Fastify, { type FastifyInstance, type FastifyServerOptions } from "fastify";
import type { AuthService } from "./auth/service.js";
import type { ConnectionService } from "./connections/service.js";
import type { CallService } from "./calls/service.js";
import type { ChatService } from "./chat/service.js";
import type { MediaGateway } from "./calls/media.js";
import type { PushService } from "./push/service.js";
import type { Config } from "./config/env.js";
import type { Database } from "./db/database.js";
import { buildLoggerOptions } from "./logger.js";
import { registerErrorHandling } from "./plugins/error-handler.js";
import { authRoutes } from "./routes/auth.js";
import { connectionRoutes } from "./routes/connections.js";
import { callRoutes, livekitWebhookRoutes } from "./routes/calls.js";
import { chatRoutes } from "./routes/chat.js";
import { deviceRoutes } from "./routes/devices.js";
import { realtimeRoutes } from "./routes/realtime.js";
import type { RealtimeHub } from "./realtime/hub.js";
import type { SettingsService } from "./settings/service.js";
import { healthRoutes } from "./routes/health.js";
import { appUpdateRoutes, type AppUpdateRouteOptions } from "./routes/app-updates.js";
import { locationRoutes } from "./routes/location.js";
import type { LocationService } from "./location/service.js";
import { snapRoutes } from "./routes/snaps.js";
import { noteRoutes } from "./routes/notes.js";
import { wellnessRoutes } from "./routes/wellness.js";
import { financeRoutes } from "./routes/finance.js";
import { loanRoutes } from "./routes/loans.js";
import { profileRoutes } from "./routes/profile.js";
import { gameRoutes } from "./routes/games.js";
import { treatRoutes } from "./routes/treats.js";
import type { TreatService } from "./treats/service.js";
import type { ProfileService } from "./profile/service.js";
import type { NoteService } from "./notes/service.js";
import type { WellnessService } from "./wellness/service.js";
import type { FinanceService } from "./finance/service.js";
import type { LoanService } from "./loans/service.js";
import type { SnapService } from "./snaps/service.js";
import type { GameService } from "./games/service.js";
import { AppError, appError } from "./errors.js";
import { UserRateLimiter } from "./connections/service.js";

export interface AppDeps {
  config: Config;
  database: Database;
  /** App-user authentication. When omitted (some tests), the /api/v1 routes are not registered. */
  auth?: AuthService;
  connections?: ConnectionService;
  calls?: CallService;
  chat?: ChatService;
  /** LiveKit gateway; needed only to verify webhooks. */
  media?: MediaGateway | null;
  push?: PushService;
  /** Live change signals over GET /api/v1/ws. */
  realtime?: { hub: RealtimeHub; recheckMs?: number; pingMs?: number };
  /** Admin settings; enables the app-version check and GET /api/v1/app/version. */
  settings?: SettingsService;
  /** In-app updates: upload by the build workflow, download by signed-in users. */
  updates?: Omit<AppUpdateRouteOptions, "auth">;
  /** Location sharing with the administrator (D-06). */
  location?: LocationService;
  /** Snaps (D-27). */
  snaps?: SnapService;
  notes?: NoteService;
  /** Daily water and medicine reminders (D-37). */
  wellness?: WellnessService;
  finance?: FinanceService;
  loans?: LoanService;
  profile?: ProfileService;
  /** Arrow Duel (D-33): live games between paired people, in memory. */
  games?: GameService;
  /** Party/Date/Gift buckets after a duel (D-34). */
  treats?: TreatService;
  /** Overrides the logger (tests pass `false` or a capturing stream). */
  logger?: FastifyServerOptions["logger"];
}

/** Several people can share one address (home Wi-Fi, a mobile network), so this only stops floods. */
export const REQUESTS_PER_IP_PER_MINUTE = 600;

export function buildApp({ config, database, auth, connections, calls, chat, media, push, realtime, settings, updates, location, snaps, notes, wellness, finance, loans, profile, games, treats, logger }: AppDeps): FastifyInstance {
  const app = Fastify({
    logger: logger ?? buildLoggerOptions(config),
    // Client-supplied request IDs are not trusted; every request gets a fresh one.
    genReqId: () => randomUUID(),
    requestIdHeader: false,
    trustProxy: config.TRUST_PROXY.length > 0 ? config.TRUST_PROXY : false,
    bodyLimit: config.BODY_LIMIT_BYTES,
    return503OnClosing: true,
    ajv: {
      customOptions: {
        // Reject unknown fields instead of silently stripping them (docs/14-api-contracts.md §1).
        removeAdditional: false,
        allErrors: false,
      },
    },
  });

  app.addHook("onSend", async (request, reply) => {
    reply.header("X-Request-Id", request.id);
    reply.header("X-Content-Type-Options", "nosniff");
    reply.header("Cache-Control", "no-store");
  });

  registerErrorHandling(app);

  app.register(healthRoutes, { database, readinessTimeoutMs: config.READINESS_DB_TIMEOUT_MS });

  if (auth) {
    app.register(async (api) => {
      // Per-route limits (in-memory store: a single backend instance, docs/02 ADR-07).
      await api.register(rateLimit, {
        global: false,
        errorResponseBuilder: (_req, context) =>
          new AppError(429, "RATE_LIMITED", "Too many requests. Try again later.", undefined, Math.ceil(context.ttl / 1000)),
      });
      // Plus one per-IP ceiling for every route, checked BEFORE authentication: routes without a limit of their own had
      // none, and requests with a made-up token (each still a database lookup) were never counted. Its own counter: a
      // second @fastify/rate-limit hook would switch the per-route limits off.
      const ceiling = new UserRateLimiter(REQUESTS_PER_IP_PER_MINUTE, 60_000);
      api.addHook("onRequest", async (request) => {
        const wait = ceiling.take(request.ip, Date.now());
        if (wait > 0) throw new AppError(429, "RATE_LIMITED", "Too many requests. Try again later.", undefined, wait);
      });
      if (settings) {
        // Apps send X-App-Version (their versionCode). Builds older than the admin's minimum are
        // refused with 426 so they show "update required" — except the version endpoint itself.
        api.addHook("onRequest", async (request) => {
          if (request.url.split("?")[0] === "/api/v1/app/version") return;
          const header = request.headers["x-app-version"];
          if (typeof header !== "string" || !/^\d{1,10}$/.test(header)) return;
          if (Number(header) < (await settings.get("app.min_supported_version_code"))) throw appError(426, "UPGRADE_REQUIRED");
        });
        api.get(
          "/app/version",
          {
            config: { rateLimit: { max: 30, timeWindow: 60_000 } },
            schema: {
              response: {
                200: {
                  type: "object",
                  additionalProperties: false,
                  required: ["minSupportedVersionCode", "latestVersionCode", "latestApkSha256", "downloadAvailable"],
                  properties: {
                    minSupportedVersionCode: { type: "integer" },
                    latestVersionCode: { type: "integer" },
                    latestApkSha256: { type: ["string", "null"] },
                    downloadAvailable: { type: "boolean" },
                  },
                },
              },
            },
          },
          async () => {
            const s = await settings.all();
            // An uploaded build newer than the admin's announcement wins, and can be downloaded in the app.
            const uploaded = await updates?.store.latest();
            if (uploaded && uploaded.versionCode >= s["app.latest_version_code"]) {
              return {
                minSupportedVersionCode: s["app.min_supported_version_code"],
                latestVersionCode: uploaded.versionCode,
                latestApkSha256: uploaded.sha256,
                downloadAvailable: true,
              };
            }
            return {
              minSupportedVersionCode: s["app.min_supported_version_code"],
              latestVersionCode: s["app.latest_version_code"],
              latestApkSha256: s["app.latest_apk_sha256"] || null,
              downloadAvailable: false,
            };
          },
        );
      }
      await api.register(authRoutes, connections ? { auth, connections } : { auth });
      if (connections) await api.register(connectionRoutes, { auth, connections });
      if (calls) await api.register(callRoutes, { auth, calls });
      if (chat) await api.register(chatRoutes, { auth, chat });
      if (push) await api.register(deviceRoutes, { auth, push });
      if (updates) await api.register(appUpdateRoutes, { auth, ...updates });
      if (location) await api.register(locationRoutes, { auth, location });
      if (snaps) await api.register(snapRoutes, { auth, snaps });
      if (notes) await api.register(noteRoutes, { auth, notes });
      if (finance) await api.register(financeRoutes, { auth, finance });
      if (loans) await api.register(loanRoutes, { auth, loans });
      if (wellness) await api.register(wellnessRoutes, { auth, wellness });
      if (profile) await api.register(profileRoutes, { auth, profile });
      if (games) await api.register(gameRoutes, { auth, games });
      if (treats) await api.register(treatRoutes, { auth, treats });
      if (realtime) {
        // 16 KB frames at most; the app sends only pongs and small game frames.
        await api.register(websocket, { options: { maxPayload: 16_384 } });
        await api.register(realtimeRoutes, { auth, ...realtime, ...(games ? { games } : {}) });
      }
    }, { prefix: "/api/v1" });
  }

  if (calls && media) app.register(livekitWebhookRoutes, { calls, media });

  app.addHook("onClose", async () => {
    await database.close();
  });

  return app;
}
