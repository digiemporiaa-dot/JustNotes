import { randomUUID } from "node:crypto";
import { existsSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildAdminApp } from "../src/admin/app.js";
import { AdminService } from "../src/admin/service.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { generateTotpSecret, totpCode, totpStep } from "../src/auth/totp.js";
import { PrismaDatabase } from "../src/db/database.js";
import { GameService, prismaPairs } from "../src/games/service.js";
import { SnapService } from "../src/snaps/service.js";
import { UserDeletion } from "../src/users/deletion.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

const PASSWORD = "a long admin passphrase 2026";

describe.skipIf(!TEST_DB_URL)("deleting a user from the Admin Console (D-41, PostgreSQL)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  const dir = mkdtempSync(join(tmpdir(), "vc-delete-"));
  let database: PrismaDatabase;
  let auth: AuthService;
  let app: FastifyInstance;
  let games: GameService;
  let cookie = "";
  let csrf = "";
  let nowMs = Date.UTC(2026, 11, 23, 12, 0, 0);
  let told: [string, string][] = [];
  let closed: string[] = [];
  let pushes: [string, unknown][] = [];
  let rooms: string[] = [];

  beforeAll(async () => {
    database = new PrismaDatabase(config, "prisma/migrations");
    const { prisma } = database;
    const hasher = new PasswordHasher({ memoryCost: 1024, timeCost: 1 });
    auth = new AuthService(prisma, hasher);
    const admin = new AdminService(prisma, hasher, config.ADMIN_TOTP_ENC_KEY!, () => new Date(nowMs));
    games = new GameService(prismaPairs(prisma));
    const deletion = new UserDeletion(prisma, {
      hub: { publish: (ids, e) => void ids.forEach((id) => told.push([id, e.type])), disconnect: (id) => void closed.push(id) },
      snaps: new SnapService(prisma, dir),
      games,
      media: { deleteRoom: async (room) => void rooms.push(room) },
      push: { notifyUser: async (id, payload) => void pushes.push([id, payload]) },
    });
    app = buildAdminApp({ config, prisma, database, auth, admin, deletion, logger: false });
    await app.ready();
  });
  afterAll(async () => {
    await app.close();
    await database.close();
  });
  beforeEach(async () => {
    await resetDatabase(database.prisma);
    [told, closed, pushes, rooms] = [[], [], [], []];
    const secret = generateTotpSecret();
    await new AdminService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }), config.ADMIN_TOTP_ENC_KEY!).createAdmin("Root", PASSWORD, secret);
    nowMs += 120_000;
    const res = await app.inject({ method: "POST", url: "/admin/login", payload: { username: "root", password: PASSWORD, totp: totpCode(secret, totpStep(nowMs)) } });
    cookie = `vc_admin=${res.cookies.find((c) => c.name === "vc_admin")!.value}`;
    csrf = /name="csrf" value="([^"]+)"/.exec((await get("/admin/users")).body)![1]!;
  });

  const get = (url: string) => app.inject({ method: "GET", url, headers: { cookie } });
  const remove = (id: string, username: string, token = csrf) =>
    app.inject({ method: "POST", url: `/admin/users/${id}/delete`, headers: { cookie }, payload: { csrf: token, username } });

  /** A row of every kind the two have together, and of every kind [a] has alone. */
  async function fill(a: string, b: string) {
    const { prisma } = database;
    const day = new Date("2026-12-23T00:00:00.000Z");
    const [userAId, userBId] = [a, b].sort() as [string, string];
    const request = await prisma.connectionRequest.create({ data: { requesterUserId: a, ownerUserId: b, status: "accepted", expiresAt: new Date(nowMs) } });
    const connection = await prisma.connection.create({ data: { userAId, userBId, createdFromRequestId: request.id } });
    const connectionId = connection.id;
    const conversation = await prisma.conversation.create({ data: { connectionId, participants: { create: [{ userId: a }, { userId: b }] } } });
    for (const [i, senderUserId] of [a, b].entries())
      await prisma.message.create({ data: { conversationId: conversation.id, seq: i + 1, epoch: 0, senderUserId, clientMessageId: randomUUID(), body: "hi" } });
    const call = await prisma.call.create({ data: { connectionId, callerUserId: b, calleeUserId: a, kind: "voice", livekitRoom: `room-${connectionId}`, status: "active" } });
    await prisma.callDiagnostic.create({ data: { callId: call.id, userId: a, summary: {} } });
    const snap = randomUUID();
    await prisma.snap.create({ data: { id: snap, connectionId, senderUserId: b, recipientUserId: a, kind: "photo", sizeBytes: 300 } });
    writeFileSync(join(dir, `${snap}.snap`), "x");
    await prisma.snapStreak.create({ data: { connectionId } });
    await prisma.nickname.create({ data: { userId: b, connectionId, nickname: "Dost" } });
    await prisma.duelTreat.create({ data: { connectionId, kind: "party", winnerId: a, loserId: b } });
    for (const [mine, other] of [[a, b], [b, a]] as const) {
      const note = await prisma.note.create({ data: { userId: mine, title: "Note" } });
      await prisma.noteLine.create({ data: { noteId: note.id, userId: other, body: "line" } });
      await prisma.waterPlan.upsert({ where: { userId: mine }, update: {}, create: { userId: mine, goal: 8, startMinute: 480, endMinute: 1320, intervalMinutes: 120 } });
      await prisma.waterDrink.create({ data: { id: randomUUID(), userId: mine, day } });
      await prisma.givenWaterPlan.create({ data: { userId: mine, setById: other, goal: 8, startMinute: 480, endMinute: 1320, intervalMinutes: 120 } });
      for (const setById of [null, other])
        await prisma.medicine.create({ data: { id: randomUUID(), userId: mine, setById, name: "Iron", times: [540], doses: { create: { day, minute: 540, status: "taken" } } } });
      await prisma.clockAlarm.create({ data: { id: randomUUID(), userId: mine, minute: 390, days: 31, enabled: true, sound: "nature", task: "shake", snoozeMinutes: 10 } });
      await prisma.financeEntry.create({ data: { id: randomUUID(), userId: mine, day, kind: "income", amount: 100, category: "salary" } });
      await prisma.financePlan.upsert({ where: { userId: mine }, update: {}, create: { userId: mine, goal: 5 } });
      await prisma.financeTip.upsert({ where: { userId_month: { userId: mine, month: new Date("2026-12-01T00:00:00Z") } }, update: {}, create: { userId: mine, month: new Date("2026-12-01T00:00:00Z"), content: {} } });
      await prisma.loan.create({ data: { id: randomUUID(), userId: mine, name: "Bike", kind: "bike", emi: 500, paid: 1, balance: 900n, nextDue: day, dueDay: 5, payments: { create: { id: randomUUID(), kind: "emi", due: day, day, amount: 500, principal: 500n } } } });
      await prisma.loanPlan.upsert({ where: { userId: mine }, update: {}, create: { userId: mine, extra: 5 } });
      await prisma.locationShare.upsert({ where: { userId: mine }, update: {}, create: { userId: mine } });
      await prisma.locationPoint.create({ data: { userId: mine, latitude: 1, longitude: 2, accuracyM: 3, precision: "precise", capturedAt: day, receivedAt: day } });
      const hash = () => new Uint8Array(Buffer.from(randomUUID().replace(/-/g, "").repeat(2), "hex"));
      await prisma.session.create({ data: { userId: mine, accessTokenHash: hash(), refreshTokenHash: hash(), accessExpiresAt: day, idleExpiresAt: day, absoluteExpiresAt: day } });
    }
    return { connectionId, conversationId: conversation.id, room: call.livekitRoom, file: join(dir, `${snap}.snap`) };
  }

  /** "table.column" of every place in the database, the audit log apart, that still has [id]; new tables are covered too. */
  async function traces(id: string): Promise<string[]> {
    const { prisma } = database;
    const columns = await prisma.$queryRaw<{ t: string; c: string }[]>`
      SELECT table_name AS t, column_name AS c FROM information_schema.columns
      WHERE table_schema = 'public' AND udt_name = 'uuid' AND table_name <> 'audit_events' ORDER BY 1, 2`;
    const found: string[] = [];
    for (const { t, c } of columns) {
      const [row] = await prisma.$queryRawUnsafe<{ n: bigint }[]>(`SELECT count(*) AS n FROM "${t}" WHERE "${c}" = $1::uuid`, id);
      if (Number(row!.n) > 0) found.push(`${t}.${c}`);
    }
    return found;
  }

  it("deletes the user with everything of theirs, and leaves the others' own things alone", async () => {
    const { prisma } = database;
    const make = async (name: string) => (await auth.createUser(name, { type: "system", id: null })).user;
    const [alice, bob, carl] = [await make("alice"), await make("bob"), await make("carl")];
    const ab = await fill(alice.id, bob.id);
    const bc = await fill(bob.id, carl.id);
    await games.invite(alice.id, ab.connectionId);
    // The test itself must see the user all over the place first.
    expect((await traces(alice.id)).length).toBeGreaterThan(20);

    const ask = await get(`/admin/users/${alice.id}/delete`);
    expect(ask.body).toContain("cannot be undone");
    expect(ask.body).toContain("<strong>bob</strong>");
    expect(ask.body).not.toContain("carl");
    expect((await remove(alice.id, " Alice ")).statusCode).toBe(303);

    expect(await traces(alice.id)).toEqual([]);
    expect(await traces(ab.connectionId)).toEqual([]);
    expect(await traces(ab.conversationId)).toEqual([]);
    expect(existsSync(ab.file)).toBe(false);
    expect(rooms).toEqual([ab.room]);
    expect(games.count()).toBe(0);
    expect(closed).toEqual([alice.id]);
    // Bob's phone reads everything again; Carl, who did not know Alice, hears nothing.
    expect(new Set(told.map(([id]) => id))).toEqual(new Set([bob.id]));
    expect(told.map(([, type]) => type)).toEqual(["call.changed", "connection.changed", "notes.changed", "wellness.changed", "finance.changed"]);
    expect(pushes).toEqual([[bob.id, { t: "wellness" }]]);

    // Bob and Carl keep what is theirs.
    expect(await prisma.connection.count()).toBe(1);
    expect(await prisma.message.count({ where: { conversationId: bc.conversationId } })).toBe(2);
    expect(existsSync(bc.file)).toBe(true);
    expect(await prisma.note.count({ where: { userId: bob.id } })).toBe(2);
    expect(await prisma.financeEntry.count({ where: { userId: bob.id } })).toBe(2);
    expect(await prisma.medicine.count({ where: { userId: bob.id } })).toBe(3);
    expect(await prisma.loanPayment.count()).toBe(await prisma.loan.count({ where: { userId: { not: alice.id } } }));

    // Only the id stays in the audit log, and the place is free again.
    const event = await prisma.auditEvent.findFirstOrThrow({ where: { action: "admin.user_deleted" } });
    expect(event).toMatchObject({ actorType: "admin", targetId: alice.id, metadata: null });
    const again = await make("alice");
    expect([again.slot, again.id === alice.id]).toEqual([alice.slot, false]);
  });

  it("deletes nobody without the right username, the form's token or a signed-in admin", async () => {
    const { user } = await auth.createUser("alice", { type: "system", id: null });
    const wrong = await remove(user.id, "alic");
    expect([wrong.statusCode, wrong.body.includes("Nothing was deleted")]).toEqual([400, true]);
    expect((await remove(user.id, "alice", "nope")).statusCode).toBe(403);
    const out = await app.inject({ method: "POST", url: `/admin/users/${user.id}/delete`, payload: { csrf, username: "alice" } });
    expect(out.headers.location).toBe("/admin/login");
    expect((await remove(randomUUID(), "alice")).statusCode).toBe(404);
    expect(await database.prisma.user.count()).toBe(1);
    expect(closed).toEqual([]);
  });

  it("still keeps connections permanent for everything else", async () => {
    const { prisma } = database;
    const [a, b] = [(await auth.createUser("alice", { type: "system", id: null })).user, (await auth.createUser("bob", { type: "system", id: null })).user];
    const [userAId, userBId] = [a.id, b.id].sort() as [string, string];
    await prisma.connection.create({ data: { userAId, userBId } });
    await expect(prisma.connection.deleteMany()).rejects.toThrow(/permanent/);
    await expect(prisma.user.delete({ where: { id: a.id } })).rejects.toThrow();
    expect(await prisma.connection.count()).toBe(1);
  });
});
