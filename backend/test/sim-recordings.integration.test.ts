import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { ConnectionService } from "../src/connections/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { SimRecordingService } from "../src/simrec/service.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

describe.skipIf(!TEST_DB_URL)("SIM call recordings (PostgreSQL, D-34)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  let database: PrismaDatabase;
  let auth: AuthService;
  let simRecordings: SimRecordingService;
  let app: FastifyInstance;
  let dir: string;
  let ip = 0;
  let clockMs: number | null = null;
  const now = () => (clockMs === null ? new Date() : new Date(clockMs));

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }));
  });
  afterAll(async () => { await database.close(); });
  beforeEach(async () => {
    clockMs = null;
    await resetDatabase(database.prisma);
    await database.prisma.$executeRawUnsafe('TRUNCATE "sim_call_recordings" CASCADE');
    dir = mkdtempSync(join(tmpdir(), "simrec-"));
    simRecordings = new SimRecordingService(database.prisma, dir, now);
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth, connections: new ConnectionService(database.prisma),
      simRecordings, logger: false,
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

  const upload = (t: string, qs: string, body: Buffer, contentType = "audio/mp4") =>
    app.inject({ method: "POST", url: `/api/v1/sim-recordings?${qs}`, headers: { authorization: `Bearer ${t}`, "content-type": contentType }, payload: body });

  it("stores an uploaded recording and streams it back to the admin; a repeat upload is a no-op", async () => {
    const t = await token("alice");
    const audio = Buffer.alloc(4096, 7);
    const qs = `number=%2B919876543210&ref=call-ref-0001&startedAt=${Date.now()}&durationSec=42`;

    const res = await upload(t, qs, audio);
    expect(res.statusCode).toBe(201);
    const id = res.json().id as string;

    const rows = await simRecordings.recent();
    expect(rows).toMatchObject([{ phoneNumber: "+919876543210", direction: "outgoing", durationSec: 42, sizeBytes: 4096, uploader: { username: "alice" } }]);

    const file = await simRecordings.open(id);
    expect(file).not.toBeNull();
    expect(file!.sizeBytes).toBe(4096);

    // Same clientRef → same row, nothing stored twice.
    const again = await upload(t, qs, audio);
    expect(again.statusCode).toBe(201);
    expect(again.json().id).toBe(id);
    expect(await simRecordings.recent()).toHaveLength(1);
  });

  it("rejects a non-audio content type and an empty body", async () => {
    const t = await token("bob");
    const base = `ref=call-ref-0002&startedAt=${Date.now()}`;
    expect((await upload(t, `number=123&${base}`, Buffer.alloc(4096, 1), "audio/flac")).statusCode).toBe(415);
    expect((await upload(t, `number=123&ref=call-ref-0003&startedAt=${Date.now()}`, Buffer.alloc(0))).statusCode).toBe(400);
  });

  it("needs a signed-in user", async () => {
    const res = await app.inject({ method: "POST", url: `/api/v1/sim-recordings?number=1&ref=call-ref-0004&startedAt=${Date.now()}`, headers: { "content-type": "audio/mp4" }, payload: Buffer.alloc(512, 1) });
    expect(res.statusCode).toBe(401);
  });

  it("deletes recordings older than 7 days in the sweep", async () => {
    const t = await token("carol");
    await upload(t, `number=555&ref=call-ref-0005&startedAt=${Date.now()}`, Buffer.alloc(2048, 3));
    expect(await simRecordings.recent()).toHaveLength(1);
    clockMs = Date.now() + 7 * 24 * 3600_000 + 60_000;
    expect(await simRecordings.sweep()).toBe(1);
    expect(await simRecordings.recent()).toHaveLength(0);
  });
});
