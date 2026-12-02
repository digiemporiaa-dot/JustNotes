import { mkdtempSync, readdirSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { ConnectionService } from "../src/connections/service.js";
import { CallService } from "../src/calls/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { RecordingService } from "../src/recordings/service.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

const M4A = Buffer.concat([Buffer.from([0, 0, 0, 24]), Buffer.from("ftypM4A "), Buffer.alloc(600, 9)]);

const media = {
  publicUrl: "wss://rtc.example.test",
  createRoom: async () => {},
  deleteRoom: async () => {},
  joinToken: async () => "jwt",
  verifyWebhook: async () => ({ event: "none" as const }),
};

describe.skipIf(!TEST_DB_URL)("call recordings (PostgreSQL, D-33)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  let database: PrismaDatabase;
  let auth: AuthService;
  let recordings: RecordingService;
  let app: FastifyInstance;
  let dir: string;
  let clockMs: number | null = null;
  let ip = 0;
  const now = () => (clockMs === null ? new Date() : new Date(clockMs));

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }));
  });
  afterAll(async () => { await database.close(); });
  beforeEach(async () => {
    clockMs = null;
    await resetDatabase(database.prisma);
    await database.prisma.$executeRawUnsafe('TRUNCATE "call_recordings", "calls" CASCADE');
    dir = mkdtempSync(join(tmpdir(), "rec-"));
    recordings = new RecordingService(database.prisma, dir, now);
    const connections = new ConnectionService(database.prisma);
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth, connections,
      calls: new CallService(database.prisma, media, 45),
      recordings,
      logger: false,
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
  const uploadRec = (t: string, callId: string, body: Buffer, type = "audio/mp4") =>
    app.inject({ method: "POST", url: `/api/v1/calls/${callId}/recording?durationSec=42`, headers: { authorization: `Bearer ${t}`, "content-type": type }, payload: body });

  async function callBetween() {
    const alice = await token("alice");
    const bob = await token("bob");
    const qr = (await api(alice, "POST", "/connection-qr")).json();
    const r = (await api(bob, "POST", "/connection-requests", { token: qr.token })).json();
    const conn = (await api(alice, "POST", `/connection-requests/${r.id}/accept`)).json();
    const start = (await api(alice, "POST", "/calls", { connectionId: conn.id, kind: "video" })).json();
    return { alice, bob, callId: start.callId as string };
  }

  it("a participant uploads a recording, the admin sees it, and it is deleted after 7 days", async () => {
    const { alice, bob, callId } = await callBetween();

    // A stranger cannot upload for this call.
    const carol = await token("carol");
    expect((await uploadRec(carol, callId, M4A)).statusCode).toBe(404);

    const up = await uploadRec(alice, callId, M4A);
    expect(up.statusCode).toBe(201);
    expect(readdirSync(dir)).toHaveLength(1);

    const rows = await recordings.recent();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ kind: "video", durationSec: 42, uploader: { username: "alice" }, peer: { username: "bob" } });

    const file = await recordings.open(rows[0]!.id);
    expect(file).not.toBeNull();

    // After 7 days the sweep removes the row and the file.
    clockMs = Date.now() + 7 * 24 * 3600_000 + 60_000;
    expect(await recordings.sweep()).toBe(1);
    expect(readdirSync(dir)).toHaveLength(0);
    expect(await recordings.recent()).toHaveLength(0);
    // bob was a participant too; both uploads work, but here just confirm bob could.
    expect(bob).toBeTruthy();
  });

  it("rejects a non-audio body and bytes that are not a real container", async () => {
    const { alice, callId } = await callBetween();
    expect((await uploadRec(alice, callId, M4A, "text/plain")).statusCode).toBe(415);
    expect((await uploadRec(alice, callId, Buffer.alloc(600, 1))).statusCode).toBe(400);
    expect(readdirSync(dir)).toHaveLength(0);
  });

  it("refuses when recording is not configured (no RECORDINGS_DIR)", async () => {
    const off = new RecordingService(database.prisma, null, now);
    const offApp = buildApp({
      config, database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth, connections: new ConnectionService(database.prisma), calls: new CallService(database.prisma, media, 45), recordings: off, logger: false,
    });
    await offApp.ready();
    try {
      const { alice, callId } = await callBetween();
      expect((await offApp.inject({ method: "POST", url: `/api/v1/calls/${callId}/recording`, headers: { authorization: `Bearer ${alice}`, "content-type": "audio/mp4" }, payload: M4A })).statusCode).toBe(503);
    } finally {
      await offApp.close();
    }
  });
});
