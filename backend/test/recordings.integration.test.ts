import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { ConnectionService } from "../src/connections/service.js";
import { CallService } from "../src/calls/service.js";
import type { MediaGateway, MediaWebhookEvent } from "../src/calls/media.js";
import { PrismaDatabase } from "../src/db/database.js";
import { RecordingService } from "../src/recordings/service.js";
import { RealtimeHub } from "../src/realtime/hub.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

describe.skipIf(!TEST_DB_URL)("call recordings via egress (PostgreSQL, D-33)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  let database: PrismaDatabase;
  let auth: AuthService;
  let recordings: RecordingService;
  let app: FastifyInstance;
  let dir: string;
  let clockMs: number | null = null;
  let ip = 0;
  const now = () => (clockMs === null ? new Date() : new Date(clockMs));

  // A fake LiveKit that records the egress calls and lets the test drive the file path.
  const egress: { started: { room: string; filepath: string; egressId: string }[]; stopped: string[] } = { started: [], stopped: [] };
  let nextEgress = 0;
  const media: MediaGateway = {
    publicUrl: "wss://rtc.example.test",
    createRoom: async () => {},
    deleteRoom: async () => {},
    joinToken: async () => "jwt",
    verifyWebhook: async () => ({ event: "none" }),
    startAudioEgress: async (room, filepath) => {
      const egressId = `EG_${++nextEgress}`;
      egress.started.push({ room, filepath, egressId });
      return egressId;
    },
    stopEgress: async (id) => { egress.stopped.push(id); },
  };

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }));
  });
  afterAll(async () => { await database.close(); });
  beforeEach(async () => {
    clockMs = null; egress.started.length = 0; egress.stopped.length = 0; nextEgress = 0;
    await resetDatabase(database.prisma);
    await database.prisma.$executeRawUnsafe('TRUNCATE "call_recordings", "calls" CASCADE');
    dir = mkdtempSync(join(tmpdir(), "rec-"));
    recordings = new RecordingService(database.prisma, dir, media, new RealtimeHub(), now);
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth, connections: new ConnectionService(database.prisma),
      calls: new CallService(database.prisma, media, 45),
      media, recordings, logger: false,
    });
    await app.ready();
  });
  afterEach(async () => { await app.close(); rmSync(dir, { recursive: true, force: true }); });

  async function token(username: string) {
    const { temporaryPassword } = await auth.createUser(username, { type: "system", id: null });
    const remoteAddress = `192.0.2.${++ip % 250}`;
    const first = (await app.inject({ method: "POST", url: "/api/v1/auth/login", payload: { username, password: temporaryPassword }, remoteAddress })).json();
    const changed = await app.inject({ method: "POST", url: "/api/v1/auth/change-password", headers: { authorization: `Bearer ${first.accessToken}` }, payload: { currentPassword: temporaryPassword, newPassword: "a long passphrase 123" }, remoteAddress });
    return changed.json().accessToken as string;
  }
  const api = (t: string, method: "GET" | "POST", url: string, payload?: object) =>
    app.inject({ method, url: `/api/v1${url}`, headers: { authorization: `Bearer ${t}` }, ...(method === "POST" ? { payload: payload ?? {} } : {}) });

  async function liveCall() {
    const alice = await token("alice");
    const bob = await token("bob");
    const qr = (await api(alice, "POST", "/connection-qr")).json();
    const r = (await api(bob, "POST", "/connection-requests", { token: qr.token })).json();
    const conn = (await api(alice, "POST", `/connection-requests/${r.id}/accept`)).json();
    const start = (await api(alice, "POST", "/calls", { connectionId: conn.id, kind: "video" })).json();
    return { alice, bob, callId: start.callId as string };
  }

  it("a participant starts and stops recording; the egress webhook finalises it for the admin", async () => {
    const { alice, callId } = await liveCall();

    // A stranger cannot start recording this call.
    const carol = await token("carol");
    expect((await api(carol, "POST", `/calls/${callId}/recording/start`)).statusCode).toBe(404);

    const started = await api(alice, "POST", `/calls/${callId}/recording/start`);
    expect(started.statusCode).toBe(200);
    expect(egress.started).toHaveLength(1);
    expect(egress.started[0]!.filepath).toBe(join(dir, `${started.json().id}.ogg`));

    // While it runs the admin sees "recording…", not yet downloadable.
    let rows = await recordings.recent();
    expect(rows).toMatchObject([{ status: "recording", uploader: { username: "alice" }, peer: { username: "bob" } }]);
    expect(await recordings.open(started.json().id)).toBeNull();

    // Pressing a second time does nothing new.
    expect((await api(alice, "POST", `/calls/${callId}/recording/start`)).json().id).toBe(started.json().id);
    expect(egress.started).toHaveLength(1);

    // Stop → the egress is stopped.
    expect((await api(alice, "POST", `/calls/${callId}/recording/stop`)).statusCode).toBe(200);
    expect(egress.stopped).toEqual([egress.started[0]!.egressId]);

    // The egress_ended webhook finalises the row. Simulate the file the egress wrote.
    writeFileSync(egress.started[0]!.filepath, Buffer.alloc(4096, 1));
    const ended: MediaWebhookEvent = { event: "egress_ended", egressId: egress.started[0]!.egressId, egressDone: "complete", egressSizeBytes: 4096, egressDurationSec: 37 };
    await recordings.finalizeFromEgress(ended);

    rows = await recordings.recent();
    expect(rows).toMatchObject([{ status: "ready", durationSec: 37, sizeBytes: 4096 }]);
    const file = await recordings.open(started.json().id);
    expect(file).not.toBeNull();

    // After 7 days the sweep removes it.
    clockMs = Date.now() + 7 * 24 * 3600_000 + 60_000;
    expect(await recordings.sweep()).toBe(1);
    expect(await recordings.recent()).toHaveLength(0);
  });

  it("a failed egress marks the recording failed, not downloadable", async () => {
    const { alice, callId } = await liveCall();
    const started = await api(alice, "POST", `/calls/${callId}/recording/start`);
    await recordings.finalizeFromEgress({ event: "egress_ended", egressId: egress.started[0]!.egressId, egressDone: "failed" });
    expect((await recordings.recent())[0]).toMatchObject({ status: "failed" });
    expect(await recordings.open(started.json().id)).toBeNull();
  });

  it("the walkie-talkie is never recorded, and recording needs a live call", async () => {
    const alice = await token("alice");
    const bob = await token("bob");
    const qr = (await api(alice, "POST", "/connection-qr")).json();
    const r = (await api(bob, "POST", "/connection-requests", { token: qr.token })).json();
    const conn = (await api(alice, "POST", `/connection-requests/${r.id}/accept`)).json();
    const talk = (await api(alice, "POST", "/calls", { connectionId: conn.id, kind: "talk" })).json();
    expect((await api(alice, "POST", `/calls/${talk.callId}/recording/start`)).statusCode).toBe(409);
    expect(egress.started).toHaveLength(0);
  });

  it("refuses when recording is not configured (no RECORDINGS_DIR)", async () => {
    const off = new RecordingService(database.prisma, null, media, new RealtimeHub(), now);
    const offApp = buildApp({
      config, database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth, connections: new ConnectionService(database.prisma), calls: new CallService(database.prisma, media, 45), media, recordings: off, logger: false,
    });
    await offApp.ready();
    try {
      const { alice, callId } = await liveCall();
      expect((await offApp.inject({ method: "POST", url: `/api/v1/calls/${callId}/recording/start`, headers: { authorization: `Bearer ${alice}` }, payload: {} })).statusCode).toBe(503);
    } finally {
      await offApp.close();
    }
  });
});
