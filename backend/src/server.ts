import { LocationService } from "./location/service.js";
import { resolve } from "node:path";
import { buildAdminApp } from "./admin/app.js";
import { SimRecordingService } from "./simrec/service.js";
import { AdminService } from "./admin/service.js";
import { buildApp } from "./app.js";
import { PasswordHasher } from "./auth/passwords.js";
import { AuthService } from "./auth/service.js";
import { ConnectionService } from "./connections/service.js";
import { CallService } from "./calls/service.js";
import { ChatService } from "./chat/service.js";
import { ProfileService } from "./profile/service.js";
import { RealtimeHub } from "./realtime/hub.js";
import { defaultSettings, SettingsService } from "./settings/service.js";
import { RetentionService } from "./retention/service.js";
import { LiveKitGateway } from "./calls/media.js";
import { createFcmTransport, PushService } from "./push/service.js";
import { ConfigError, loadConfig, requireAdminKey } from "./config/env.js";
import { PrismaDatabase } from "./db/database.js";
import { audit } from "./auth/audit.js";
import { AppUpdateStore } from "./updates/store.js";
import { SnapService } from "./snaps/service.js";
import { RecordingService } from "./recordings/service.js";
import { NoteService } from "./notes/service.js";

async function main() {
  let config;
  try {
    config = loadConfig();
    requireAdminKey(config);
  } catch (err) {
    if (err instanceof ConfigError) {
      // Messages name variables and rules only, never values.
      console.error(err.message);
      process.exit(1);
    }
    throw err;
  }

  const database = new PrismaDatabase(config, resolve(config.MIGRATIONS_DIR));
  const hasher = new PasswordHasher({ memoryCost: config.ARGON2_MEMORY_KIB, timeCost: config.ARGON2_TIME_COST });
  const auth = new AuthService(database.prisma, hasher);
  const admin = new AdminService(database.prisma, hasher, requireAdminKey(config));
  const media =
    config.LIVEKIT_PUBLIC_URL && config.LIVEKIT_API_URL && config.LIVEKIT_API_KEY && config.LIVEKIT_API_SECRET
      ? new LiveKitGateway(config.LIVEKIT_PUBLIC_URL, config.LIVEKIT_API_URL, config.LIVEKIT_API_KEY, config.LIVEKIT_API_SECRET)
      : null;
  // Admin Console settings; these defaults apply until the admin changes a value (docs/05 §5).
  const settings = new SettingsService(database.prisma, defaultSettings(config.CALL_RING_TIMEOUT_SECONDS));
  const transport = config.FCM_CREDENTIALS_FILE ? await createFcmTransport(config.FCM_CREDENTIALS_FILE) : null;
  let logPush: (msg: string, extra?: Record<string, unknown>) => void = () => {};
  const push = new PushService(database.prisma, transport, (msg, extra) => logPush(msg, extra), () => settings.get("push.enabled"));
  const hub = new RealtimeHub();
  const connections = new ConnectionService(database.prisma, undefined, hub);
  const calls = new CallService(database.prisma, media, config.CALL_RING_TIMEOUT_SECONDS, undefined, push, hub, settings);
  // Messages send a content-free "new message" push again (D-24 as changed by the owner on 2026-11-13).
  const chat = new ChatService(database.prisma, undefined, push, hub, settings);
  // An unanswered call leaves a "Missed call" line in the pair's chat (owner request 2026-11-13).
  calls.onMissed = (call) => {
    void chat.recordMissedCall(call.connectionId, call.callerUserId, call.kind).catch(() => logPush("missed-call line not written"));
  };
  const updates = config.APP_UPDATES_DIR
    ? {
        store: new AppUpdateStore(config.APP_UPDATES_DIR),
        ...(config.APP_UPLOAD_TOKEN ? { uploadToken: config.APP_UPLOAD_TOKEN } : {}),
        onPublished: (meta: { versionCode: number; sha256: string; size: number }) =>
          audit(database.prisma, { actorType: "system", action: "app.apk_published", metadata: { ...meta } }),
      }
    : undefined;
  const location = new LocationService(database.prisma);
  const snaps = new SnapService(database.prisma, config.SNAPS_DIR ?? null, undefined, push, hub);
  const recordings = new RecordingService(database.prisma, config.RECORDINGS_DIR ?? null, media, hub);
  const simRecordings = new SimRecordingService(database.prisma, config.RECORDINGS_DIR ?? null);
  connections.snaps = snaps;
  const app = buildApp({ config, database, auth, connections, calls, chat, media, push, realtime: { hub }, settings, location, snaps, notes: new NoteService(database.prisma, hub), profile: new ProfileService(database.prisma, chat), recordings, ...(simRecordings.enabled ? { simRecordings } : {}), ...(updates ? { updates } : {}) });
  logPush = (msg, extra) => app.log.warn(extra ?? {}, msg);
  // The database is owned (and closed) by the public app; the admin app shares it.
  const adminApp = buildAdminApp({ config, prisma: database.prisma, database, auth, admin, media, pushEnabled: push.enabled, realtime: hub, settings, location, ...(config.RECORDINGS_DIR ? { recordings } : {}), ...(simRecordings.enabled ? { simRecordings } : {}) });

  const retention = new RetentionService(database.prisma);
  /**
   * Runs [task] unless its previous run is still going (audit 2026-12-02): with a slow database, a sweep every
   * 5 s would otherwise start again before the last one ended, and the runs would pile up.
   */
  const oneAtATime = (name: string, task: () => Promise<unknown>) => {
    let running = false;
    return () => {
      if (running) return;
      running = true;
      task()
        .catch((err: unknown) => app.log.warn({ err }, `${name} failed`))
        .finally(() => {
          running = false;
        });
    };
  };
  // Hourly housekeeping: spent QR tokens and records past their retention period (D-12).
  // Failures are logged and retried next hour.
  const housekeeping = setInterval(() => {
    connections.cleanup().catch((err: unknown) => app.log.warn({ err }, "qr token cleanup failed"));
    retention.purge().catch((err: unknown) => app.log.warn({ err }, "retention purge failed"));
  }, 60 * 60 * 1000);
  housekeeping.unref();
  // Ring timeouts and stuck calls: checked every 5 seconds.
  const callSweep = setInterval(oneAtATime("call sweep", () => calls.sweep()), 5_000);
  callSweep.unref();
  // Active calls whose LiveKit room is gone (e.g. LiveKit restarted mid-call): checked every 30 seconds.
  const orphanSweep = setInterval(oneAtATime("call room check", () => calls.endOrphaned()), 30_000);
  orphanSweep.unref();
  // Chat exits by lapsed presence lease and the 24 h backstop (D-02): checked every 15 seconds.
  const chatSweep = setInterval(oneAtATime("chat sweep", () => chat.sweep()), 15_000);
  chatSweep.unref();
  // Unopened snaps are deleted after 24 h (D-27): checked every 10 minutes.
  const snapSweep = setInterval(oneAtATime("snap sweep", () => snaps.sweep()), 10 * 60_000);
  snapSweep.unref();
  // Call recordings (D-33): delete those older than 7 days, checked hourly.
  const recordingSweep = setInterval(oneAtATime("recording sweep", () => recordings.sweep()), 60 * 60_000);
  recordingSweep.unref();
  // SIM call recordings (D-34): delete those older than 7 days, checked hourly.
  const simRecordingSweep = setInterval(oneAtATime("sim recording sweep", () => simRecordings.sweep()), 60 * 60_000);
  simRecordingSweep.unref();

  let shuttingDown = false;
  const shutdown = (signal: string) => {
    if (shuttingDown) return;
    shuttingDown = true;
    clearInterval(housekeeping);
    clearInterval(callSweep);
    clearInterval(orphanSweep);
    clearInterval(chatSweep);
    clearInterval(snapSweep);
    clearInterval(recordingSweep);
    clearInterval(simRecordingSweep);
    app.log.info({ signal }, "shutting down");
    const force = setTimeout(() => {
      app.log.error("shutdown timed out, forcing exit");
      process.exit(1);
    }, config.SHUTDOWN_TIMEOUT_MS);
    force.unref();
    adminApp
      .close()
      .then(() => app.close())
      .then(() => {
        app.log.info("shutdown complete");
        process.exit(0);
      })
      .catch((err: unknown) => {
        app.log.error({ err }, "error during shutdown");
        process.exit(1);
      });
  };
  process.once("SIGTERM", () => shutdown("SIGTERM"));
  process.once("SIGINT", () => shutdown("SIGINT"));
  process.on("unhandledRejection", (reason) => {
    app.log.fatal({ err: reason }, "unhandled promise rejection");
    shutdown("unhandledRejection");
  });

  await app.listen({ host: config.HOST, port: config.PORT });
  await adminApp.listen({ host: config.ADMIN_HOST, port: config.ADMIN_PORT });

  // Start even if the database is down, so liveness works and /readyz reports the problem.
  const readiness = await database.checkReadiness(config.READINESS_DB_TIMEOUT_MS);
  // Catch up at once on what happened while the server was down (docs/16 §5): chat leases that
  // lapsed are exits, messages past 24 h go, and calls left ringing or unjoined are closed.
  if (readiness.ready) {
    await chat.sweep().catch((err: unknown) => app.log.warn({ err }, "startup chat sweep failed"));
    await calls.sweep().catch((err: unknown) => app.log.warn({ err }, "startup call sweep failed"));
    await retention.purge().catch((err: unknown) => app.log.warn({ err }, "startup retention purge failed"));
  }
  if (!media) app.log.warn("LiveKit not configured: calling returns 503 MEDIA_UNAVAILABLE");
  if (!push.enabled) app.log.warn("FCM not configured: incoming calls ring only while the app is open");
  if (readiness.ready) app.log.info("database ready");
  else app.log.warn({ problems: readiness.problems }, "database not ready at startup");
}

main().catch((err: unknown) => {
  console.error("fatal startup error", err instanceof Error ? err.message : err);
  process.exit(1);
});
