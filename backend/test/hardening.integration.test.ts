import { randomUUID } from "node:crypto";
import { mkdtempSync, readdirSync, readlinkSync, rmSync } from "node:fs";
import { request as httpRequest } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { AdminLoginError, AdminService } from "../src/admin/service.js";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { generateTotpSecret, totpCode, totpStep } from "../src/auth/totp.js";
import type { MediaGateway } from "../src/calls/media.js";
import { CallService } from "../src/calls/service.js";
import { ChatService } from "../src/chat/service.js";
import { ConnectionService } from "../src/connections/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { FinanceService } from "../src/finance/service.js";
import { GameService, prismaPairs } from "../src/games/service.js";
import { LoanService } from "../src/loans/service.js";
import { LocationService } from "../src/location/service.js";
import { NoteService } from "../src/notes/service.js";
import { ProfileService } from "../src/profile/service.js";
import { SnapService } from "../src/snaps/service.js";
import { TreatService } from "../src/treats/service.js";
import { WellnessService } from "../src/wellness/service.js";
import { captureLogs, resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

/** Regression tests of the security review of 2027-01-02, and one sweep over every area with a user who is connected with nobody. */
describe.skipIf(!TEST_DB_URL)("hardening (PostgreSQL)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  const hasher = new PasswordHasher({ memoryCost: 1024, timeCost: 1 });
  const today = new Date().toISOString().slice(0, 10);
  const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.alloc(600, 7)]);
  const LOAN = (name: string) => ({ name, kind: "personal", emi: 1_000_000, rate: 1200, tenure: 12, paid: 0, nextDue: new Date(Date.now() + 5 * 86_400_000).toISOString().slice(0, 10), auto: false });
  let database: PrismaDatabase;
  let auth: AuthService;
  let treats: TreatService;
  let app: FastifyInstance;
  let logs: string[];
  let dir: string;
  let ip = 0;

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, hasher);
  });
  afterAll(() => database.close());
  beforeEach(async () => {
    await resetDatabase(database.prisma);
    dir = mkdtempSync(join(tmpdir(), "hardening-"));
    const captured = captureLogs(config);
    logs = captured.lines;
    const media: MediaGateway = { publicUrl: "wss://rtc.example.test", createRoom: async () => {}, deleteRoom: async () => {}, joinToken: async () => "jwt", verifyWebhook: async () => ({ event: "none" }) };
    const chat = new ChatService(database.prisma);
    const finance = new FinanceService(database.prisma);
    treats = new TreatService(database.prisma);
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth,
      connections: new ConnectionService(database.prisma),
      calls: new CallService(database.prisma, media, 45),
      chat,
      location: new LocationService(database.prisma),
      snaps: new SnapService(database.prisma, dir),
      notes: new NoteService(database.prisma),
      wellness: new WellnessService(database.prisma),
      finance,
      loans: new LoanService(database.prisma, null, finance),
      profile: new ProfileService(database.prisma, chat),
      games: new GameService(prismaPairs(database.prisma)),
      treats,
      logger: captured.logger,
    });
    await app.ready();
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  interface Person { id: string; name: string; token: string }
  async function login(name: string): Promise<Person> {
    const { user, temporaryPassword } = await auth.createUser(name, { type: "system", id: null });
    await database.prisma.user.update({ where: { id: user.id }, data: { mustChangePassword: false } });
    const r = await auth.login(name, temporaryPassword, { ip: null });
    return { id: user.id, name, token: r.accessToken };
  }
  async function connect(a: Person, b: Person) {
    const [userAId, userBId] = [a.id, b.id].sort() as [string, string];
    const c = await database.prisma.connection.create({ data: { userAId, userBId } });
    const v = await database.prisma.conversation.create({ data: { connectionId: c.id, participants: { create: [{ userId: userAId }, { userId: userBId }] } } });
    return { id: c.id, conversationId: v.id };
  }
  const as = (p: Person, method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE", url: string, payload?: object | Buffer, type?: string) =>
    app.inject({ method, url: `/api/v1${url}`, headers: { authorization: `Bearer ${p.token}`, ...(type ? { "content-type": type } : {}) }, ...(payload ? { payload } : {}), remoteAddress: `203.0.113.${++ip % 250}` });

  describe("administrator sign-in", () => {
    const password = "a long admin passphrase 2026";
    async function admin() {
      const nowMs = Date.UTC(2026, 9, 24, 12, 0, 0);
      const service = new AdminService(database.prisma, hasher, config.ADMIN_TOTP_ENC_KEY!, () => new Date(nowMs));
      const secret = generateTotpSecret();
      await service.createAdmin("root", password, secret);
      return { service, code: totpCode(secret, totpStep(nowMs)) };
    }

    it("counts every wrong try, also those sent at the same moment", async () => {
      const { service } = await admin();
      const tries = await Promise.allSettled(Array.from({ length: 12 }, () => service.login("root", "wrong password", "000000")));
      const reasons = tries.map((t) => ((t as PromiseRejectedResult).reason as AdminLoginError).reason);
      // Five are looked at, then the pause begins for the rest.
      expect(reasons).toEqual([...Array<string>(5).fill("invalid"), ...Array<string>(7).fill("throttled")]);
      expect((await database.prisma.adminAccount.findFirstOrThrow()).failedLoginCount).toBe(5);
    });

    it("accepts one authenticator code once, also when it is sent twice at the same moment", async () => {
      const { service, code } = await admin();
      const both = await Promise.allSettled(Array.from({ length: 6 }, () => service.login("root", password, code)));
      expect(both.filter((r) => r.status === "fulfilled")).toHaveLength(1);
      expect(await database.prisma.adminSession.count()).toBe(1);
    });
  });

  it("a password reset while someone signs in with the old password leaves no session behind", async () => {
    const { user, temporaryPassword } = await auth.createUser("alice", { type: "system", id: null });
    const verify = hasher.verify.bind(hasher);
    // The reset lands just after the old password was found right.
    const spy = vi.spyOn(hasher, "verify").mockImplementationOnce(async (hash, password) => {
      const ok = await verify(hash, password);
      await auth.resetPassword(user.id, { type: "system", id: null });
      return ok;
    });
    await expect(auth.login("alice", temporaryPassword, { ip: null })).rejects.toMatchObject({ statusCode: 401 });
    spy.mockRestore();
    expect(await database.prisma.session.count({ where: { userId: user.id, revokedAt: null } })).toBe(0);
  });

  it("a password reset while the user changes the password wins, and its temporary password works", async () => {
    const alice = await login("alice");
    const old = "a long passphrase 123";
    await database.prisma.user.update({ where: { id: alice.id }, data: { passwordHash: await hasher.hash(old) } });
    const verify = hasher.verify.bind(hasher);
    let temporary = "";
    const spy = vi.spyOn(hasher, "verify").mockImplementationOnce(async (hash, password) => {
      const ok = await verify(hash, password);
      temporary = await auth.resetPassword(alice.id, { type: "system", id: null });
      return ok;
    });
    expect((await as(alice, "POST", "/auth/change-password", { currentPassword: old, newPassword: "another passphrase 456" })).statusCode).toBe(401);
    spy.mockRestore();
    expect((await auth.login("alice", temporary, { ip: null })).user.mustChangePassword).toBe(true);
  });

  it("an upload that breaks off leaves no open file and no data behind", async () => {
    const [alice, bob] = [await login("alice"), await login("bob")];
    const c = await connect(alice, bob);
    await app.listen({ port: 0, host: "127.0.0.1" });
    const { port } = app.server.address() as AddressInfo;
    const open = () => readdirSync("/proc/self/fd").filter((fd) => { try { return readlinkSync(`/proc/self/fd/${fd}`).startsWith(dir); } catch { return false; } });
    for (let i = 0; i < 5; i++) {
      await new Promise<void>((resolve) => {
        const r = httpRequest({ port, host: "127.0.0.1", method: "POST", path: `/api/v1/connections/${c.id}/snaps?kind=video`, headers: { authorization: `Bearer ${alice.token}`, "content-type": "video/mp4", "content-length": 5_000_000 } });
        r.on("error", () => undefined);
        r.on("close", () => resolve());
        r.write(Buffer.alloc(1_000_000, 1));
        setTimeout(() => r.destroy(), 80);
      });
    }
    await vi.waitFor(() => expect({ files: readdirSync(dir), open: open() }).toEqual({ files: [], open: [] }), { timeout: 3_000 });
  });

  it("text the database refuses never gets into the logs", async () => {
    const [alice, bob] = [await login("alice"), await login("bob")];
    const c = await connect(alice, bob);
    // PostgreSQL cannot store NUL, so each of these fails in the database, with the text among its arguments.
    const text = "SENTINEL\u0000private";
    const medicine = { name: text, dose: "", times: [480] };
    const note = (await as(alice, "POST", "/notes", { title: "t", body: "b" })).json();
    const sent = {
      note: await as(alice, "POST", "/notes", { title: text, body: text }),
      line: await as(bob, "POST", `/notes/${note.id}/lines`, { body: text }),
      nickname: await as(alice, "PUT", `/connections/${c.id}/nickname`, { nickname: text }),
      medicine: await as(alice, "PUT", `/wellness/medicines/${randomUUID()}`, medicine),
      given: await as(alice, "PUT", `/wellness/people/bob/medicines/${randomUUID()}`, medicine),
      alarm: await as(alice, "PUT", `/wellness/alarms/${randomUUID()}`, { minute: 400, days: 0, label: text, enabled: true, sound: "nature", task: "shake", snoozeMinutes: 5 }),
      finance: await as(alice, "PUT", `/finance/entries/${randomUUID()}`, { day: today, kind: "expense", amount: 100, category: "food", note: text }),
      loan: await as(alice, "PUT", `/loans/${randomUUID()}`, LOAN(text)),
      chat: await as(alice, "POST", `/conversations/${c.conversationId}/messages`, { clientMessageId: randomUUID(), epoch: 0, text }),
    };
    for (const [what, r] of Object.entries(sent)) {
      expect({ what, refused: r.statusCode >= 400, told: r.body.includes("SENTINEL") }).toEqual({ what, refused: true, told: false });
    }
    expect(logs.length).toBeGreaterThan(9);
    expect(logs.join("\n")).not.toContain("SENTINEL");
  });

  it("someone connected with nobody can neither see nor change anything of two connected people", async () => {
    const [alice, bob, eve] = [await login("alice"), await login("bob"), await login("eve")];
    const c = await connect(alice, bob);
    const secret = "SENTINEL private";
    const ids = { medicine: randomUUID(), given: randomUUID(), drink: randomUUID(), alarm: randomUUID(), entry: randomUUID(), loan: randomUUID(), payment: randomUUID() };
    const ok = async (r: Promise<{ statusCode: number; body: string; json(): ReturnType<typeof JSON.parse> }>) => {
      const res = await r;
      expect({ status: res.statusCode < 300, body: res.statusCode < 300 ? "" : res.body }).toEqual({ status: true, body: "" });
      return res;
    };
    // One of everything, made the way the app makes it.
    const note = (await ok(as(alice, "POST", "/notes", { title: secret, body: secret }))).json();
    const line = (await ok(as(bob, "POST", `/notes/${note.id}/lines`, { body: secret }))).json().lines[0];
    await ok(as(alice, "PUT", `/wellness/medicines/${ids.medicine}`, { name: secret, dose: "1", times: [480] }));
    await ok(as(bob, "PUT", `/wellness/people/alice/medicines/${ids.given}`, { name: secret, dose: "1", times: [480] }));
    await ok(as(alice, "PUT", `/wellness/water/drinks/${ids.drink}`, { day: today }));
    await ok(as(alice, "PUT", `/wellness/alarms/${ids.alarm}`, { minute: 400, days: 0, label: secret, enabled: true, sound: "nature", task: "shake", snoozeMinutes: 5 }));
    await ok(as(alice, "PUT", `/finance/entries/${ids.entry}`, { day: today, kind: "expense", amount: 12345, category: "food", note: secret }));
    await ok(as(alice, "PUT", `/loans/${ids.loan}`, LOAN(secret)));
    await ok(as(alice, "POST", `/loans/${ids.loan}/payments`, { id: ids.payment, kind: "extra", amount: 1000, day: today, finance: false }));
    const message = (await ok(as(alice, "POST", `/conversations/${c.conversationId}/messages`, { clientMessageId: randomUUID(), epoch: 0, text: secret }))).json();
    const snap = (await ok(as(alice, "POST", `/connections/${c.id}/snaps?kind=photo`, JPEG, "image/jpeg"))).json();
    const call = (await ok(as(alice, "POST", "/calls", { connectionId: c.id, kind: "voice" }))).json();
    const game = (await ok(as(alice, "POST", `/connections/${c.id}/game`, { kind: "arrow" }))).json();
    await treats.award(c.id, alice.id, bob.id, "gift");
    const treat = (await ok(as(bob, "GET", `/connections/${c.id}/treats`))).json().items[0];
    await ok(as(bob, "POST", `/treats/${treat.id}/photo`, JPEG, "image/jpeg"));
    const qr = (await ok(as(alice, "POST", "/connection-qr", {}))).json();
    const carol = await login("carol");
    const request = (await ok(as(carol, "POST", "/connection-requests", { token: qr.token }))).json();

    const tables = ["notes", "note_lines", "medicines", "medicine_doses", "water_drinks", "given_water_plans", "clock_alarms", "finance_entries", "loans", "loan_payments", "messages", "conversations", "nicknames", "snaps", "calls", "duel_treats", "connections", "connection_requests"];
    const state = async () => JSON.stringify(await Promise.all(tables.map((t) => database.prisma.$queryRawUnsafe(`SELECT md5(coalesce(string_agg(t::text, '|' ORDER BY t::text), '')) AS h FROM "${t}" t`))));
    const before = await state();

    const conv = `/conversations/${c.conversationId}`;
    const attempts: [Parameters<typeof as>[1], string, (object | Buffer)?, string?][] = [
      ["GET", `/notes/${note.id}`], ["PATCH", `/notes/${note.id}`, { title: "x" }], ["DELETE", `/notes/${note.id}`], ["POST", "/notes", { id: note.id, title: "x", body: "x" }],
      ["POST", `/notes/${note.id}/lines`, { body: "x" }], ["DELETE", `/notes/${note.id}/lines/${line.id}`],
      ["PUT", `/wellness/medicines/${ids.medicine}`, { name: "x", dose: "", times: [480] }], ["PUT", `/wellness/people/alice/medicines/${ids.given}`, { name: "x", dose: "", times: [480] }],
      ["DELETE", `/wellness/people/alice/medicines/${ids.given}`], ["PUT", "/wellness/people/alice/water", { goal: 8, startMinute: 400, endMinute: 1200, intervalMinutes: 60 }],
      ["DELETE", "/wellness/people/alice/water"], ["PUT", `/wellness/medicines/${ids.medicine}/doses/${today}/480`, { status: "taken" }], ["DELETE", `/wellness/medicines/${ids.medicine}/doses/${today}/480`],
      ["PUT", `/wellness/alarms/${ids.alarm}`, { minute: 1, days: 0, label: "", enabled: true, sound: "nature", task: "shake", snoozeMinutes: 5 }],
      ["PUT", `/finance/entries/${ids.entry}`, { day: today, kind: "expense", amount: 1, category: "food", note: "" }],
      ["PUT", `/loans/${ids.loan}`, LOAN("x")], ["POST", `/loans/${ids.loan}/payments`, { id: randomUUID(), kind: "extra", amount: 1, day: today, finance: false }], ["DELETE", `/loans/${ids.loan}/payments/${ids.payment}`],
      ["GET", `${conv}/messages`], ["POST", `${conv}/enter`, {}], ["POST", `${conv}/leave`, { leaveId: randomUUID() }], ["POST", `${conv}/heartbeat`, { leaseId: randomUUID() }], ["POST", `${conv}/typing`, {}],
      ["POST", `${conv}/messages`, { clientMessageId: randomUUID(), epoch: 0, text: "x" }], ["POST", `${conv}/read`, { seq: 1 }], ["PUT", `${conv}/disappearing`, { seconds: 60 }],
      ["PUT", `${conv}/messages/${message.id}/reaction`, { emoji: "👍" }], ["DELETE", `${conv}/messages/${message.id}/reaction`],
      ["PUT", `/connections/${c.id}/nickname`, { nickname: "x" }], ["POST", `/connections/${c.id}/snaps?kind=photo`, JPEG, "image/jpeg"], ["POST", `/snaps/${snap.id}/open`, {}],
      ["POST", "/calls", { connectionId: c.id, kind: "video" }], ["GET", `/calls/${call.callId}`], ["POST", `/calls/${call.callId}/accept`, {}], ["POST", `/calls/${call.callId}/token`, {}],
      ["POST", `/calls/${call.callId}/decline`, {}], ["POST", `/calls/${call.callId}/cancel`, {}], ["POST", `/calls/${call.callId}/end`, { reason: "hangup" }], ["POST", `/calls/${call.callId}/diagnostics`, { summary: { a: 1 } }],
      ["GET", `/connections/${c.id}/game`], ["POST", `/connections/${c.id}/game`, { kind: "arrow" }], ["POST", `/games/${game.id}/accept`, {}], ["POST", `/games/${game.id}/leave`, {}],
      ["GET", `/connections/${c.id}/treats`], ["GET", `/treats/${treat.id}/photo`], ["POST", `/treats/${treat.id}/photo`, JPEG, "image/jpeg"], ["POST", `/treats/${treat.id}/approve`, {}], ["POST", `/treats/${treat.id}/reject`, {}],
      ["POST", `/connection-requests/${request.id}/accept`, {}], ["POST", `/connection-requests/${request.id}/reject`, {}], ["POST", `/connection-requests/${request.id}/cancel`, {}],
    ];
    for (const [method, url, body, type] of attempts) {
      const r = await as(eve, method, url, body, type);
      expect({ route: `${method} ${url}`, status: [404, 409].includes(r.statusCode) ? "refused" : r.statusCode, leak: r.body.includes("SENTINEL") }).toEqual({ route: `${method} ${url}`, status: "refused", leak: false });
    }
    // These answer alike whether there was anything or not; what counts is that nothing went (below).
    for (const url of [`/wellness/medicines/${ids.medicine}`, `/wellness/water/drinks/${ids.drink}`, `/wellness/alarms/${ids.alarm}`, `/finance/entries/${ids.entry}`, `/loans/${ids.loan}`]) {
      expect((await as(eve, "DELETE", url)).statusCode).toBe(204);
    }
    // And the lists hold only the stranger's own.
    for (const url of ["/notes", `/wellness?day=${today}`, `/finance/${today.slice(0, 7)}`, "/loans", "/snaps", "/connections", "/connection-requests", "/calls/current", "/games"]) {
      const r = await as(eve, "GET", url);
      expect({ url, status: r.statusCode, leak: /SENTINEL|alice|bob|12345/.test(r.body) }).toEqual({ url, status: 200, leak: false });
    }
    expect(await state()).toBe(before);

    // The two connected people still have what is theirs; the loan stays with its owner alone.
    expect((await as(bob, "GET", `/notes/${note.id}`)).body).toContain("SENTINEL");
    expect((await as(bob, "GET", `${conv}/messages`)).body).toContain("SENTINEL");
    expect((await as(bob, "GET", `/finance/${today.slice(0, 7)}`)).body).toContain("12345");
    expect((await as(bob, "GET", "/loans")).body).not.toContain("SENTINEL");
    expect((await as(alice, "GET", "/loans")).body).toContain("SENTINEL");
    expect((await as(bob, "POST", `/snaps/${snap.id}/open`, {})).statusCode).toBe(200);
  }, 30_000);
});
