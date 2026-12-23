import { randomUUID } from "node:crypto";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { AiError, type AiRequest, type AiTips } from "../src/ai/client.js";
import { AiService } from "../src/ai/service.js";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { FinanceService, TIPS_PER_DAY } from "../src/finance/service.js";
import { captureLogs, resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

const KEY = "sk-test-0123456789-WXYZ";

describe.skipIf(!TEST_DB_URL)("monthly finance (PostgreSQL)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  const admin = randomUUID();
  let database: PrismaDatabase;
  let auth: AuthService;
  let app: FastifyInstance;
  let ai: AiService;
  let ip = 0;
  let signals: string[][] = [];
  let asked: AiRequest[] = [];
  let answer: () => Promise<AiTips>;
  let logs: ReturnType<typeof captureLogs>;
  const good: AiTips = { summary: "Accha mahina.", tips: [{ title: "Bahar khana", detail: "Kam karein.", savesRupees: 1500.4 }] };
  const today = new Date().toISOString().slice(0, 10);
  const month = today.slice(0, 7);
  const before = new Date(Date.UTC(Number(month.slice(0, 4)), Number(month.slice(5)) - 2, 1)).toISOString().slice(0, 10);

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }));
  });
  afterAll(async () => {
    await database.close();
  });
  beforeEach(async () => {
    await resetDatabase(database.prisma);
    await database.prisma.aiProvider.deleteMany();
    signals = [];
    asked = [];
    answer = async () => good;
    logs = captureLogs(config);
    ai = new AiService(database.prisma, config.ADMIN_TOTP_ENC_KEY!, async (r) => (asked.push(r), answer()), (extra) => app.log.warn(extra, "ai request failed"));
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth,
      finance: new FinanceService(database.prisma, ai, { publish: (ids, e) => void (e.type === "finance.changed" && signals.push([...ids].sort())) }),
      logger: logs.logger,
    });
    await app.ready();
  });
  afterEach(async () => {
    await app.close();
  });

  async function login(username: string) {
    const { user, temporaryPassword } = await auth.createUser(username, { type: "system", id: null });
    const remoteAddress = `203.0.115.${++ip % 250}`;
    const first = (await app.inject({ method: "POST", url: "/api/v1/auth/login", payload: { username, password: temporaryPassword }, remoteAddress })).json();
    const changed = await app.inject({
      method: "POST",
      url: "/api/v1/auth/change-password",
      headers: { authorization: `Bearer ${first.accessToken}` },
      payload: { currentPassword: temporaryPassword, newPassword: "a long passphrase 123" },
      remoteAddress,
    });
    return { id: user.id, token: changed.json().accessToken as string };
  }
  const connect = async (a: string, b: string) => {
    const [userAId, userBId] = [a, b].sort() as [string, string];
    await database.prisma.connection.create({ data: { userAId, userBId } });
  };
  const req = (token: string, method: "GET" | "PUT" | "DELETE" | "POST", url: string, payload?: object) =>
    app.inject({ method, url: `/api/v1${url}`, headers: { authorization: `Bearer ${token}` }, ...(payload ? { payload } : {}) });
  const read = async (token: string, m = month) => (await req(token, "GET", `/finance/${m}`)).json();
  const entry = (kind: string, amount: number, category: string, day = today, note = "") => ({ day, kind, amount, category, note });
  const add = async (token: string, e: object, id: string = randomUUID()) => {
    expect((await req(token, "PUT", `/finance/entries/${id}`, e)).statusCode).toBe(204);
    return id;
  };

  it("adds up the month, keeps the history and gives the score", async () => {
    const alice = await login("alice");
    expect(await read(alice.token)).toMatchObject({ ai: null, people: [{ mine: true, username: "alice", goal: null, score: null, entries: [], tips: null }] });
    await add(alice.token, entry("income", 50_000_00, "salary"));
    const food = await add(alice.token, entry("expense", 12_345_50, "food", today, "  Kirana "));
    await add(alice.token, entry("saving", 5_000_00, "deposit"));
    await add(alice.token, entry("income", 40_000_00, "salary", before));
    await add(alice.token, entry("expense", 39_000_00, "rent", before));
    expect((await req(alice.token, "PUT", "/finance/goal", { goal: 10_000_00 })).statusCode).toBe(204);

    let mine = (await read(alice.token)).people[0];
    expect(mine.history).toHaveLength(6);
    expect(mine.history.at(-1)).toEqual({ month, income: 50_000_00, expense: 12_345_50, putAside: 5_000_00 });
    expect(mine.history.at(-2)).toEqual({ month: before.slice(0, 7), income: 40_000_00, expense: 39_000_00, putAside: 0 });
    // Carried over from all earlier months; the money put aside is no longer in hand.
    expect(mine.opening).toBe(1_000_00);
    const older = new Date(Date.UTC(Number(before.slice(0, 4)), Number(before.slice(5, 7)) - 2, 15)).toISOString().slice(0, 10);
    const old = [await add(alice.token, entry("income", 7_000_00, "gift", older)), await add(alice.token, entry("saving", 9_500_00, "gold", older))];
    expect((await read(alice.token)).people[0].opening).toBe(-1_500_00);
    expect((await read(alice.token, before.slice(0, 7))).people[0].opening).toBe(-2_500_00);
    expect((await read(alice.token, older.slice(0, 7))).people[0].opening).toBe(0);
    for (const id of old) await req(alice.token, "DELETE", `/finance/entries/${id}`);
    expect(mine.score).toEqual({ total: 100, saving: 50, goal: 30, better: 20 });
    expect(mine.entries).toHaveLength(3);
    expect(mine.entries.find((e: { id: string }) => e.id === food)).toEqual({ id: food, day: today, kind: "expense", amount: 12_345_50, category: "food", note: "Kirana" });
    expect((await read(alice.token, before.slice(0, 7))).people[0].entries).toHaveLength(2);

    // Sent again with another amount: changed, not doubled.
    await add(alice.token, entry("expense", 1_000_00, "food"), food);
    mine = (await read(alice.token)).people[0];
    expect(mine.history.at(-1).expense).toBe(1_000_00);
    for (let i = 0; i < 2; i++) expect((await req(alice.token, "DELETE", `/finance/entries/${food}`)).statusCode).toBe(204);
    expect((await read(alice.token)).people[0].history.at(-1).expense).toBe(0);
    expect((await req(alice.token, "PUT", "/finance/goal", { goal: null })).statusCode).toBe(204);
    expect((await read(alice.token)).people[0].goal).toBeNull();
  });

  it("shows everything to connected people only, and lets nobody change another's", async () => {
    const [alice, bob, carol] = [await login("alice"), await login("bob"), await login("carol")];
    await connect(alice.id, bob.id);
    const id = await add(alice.token, entry("expense", 450_00, "eatingout", today, "Zomato"));
    await vi.waitFor(() => expect(signals).toEqual([[alice.id, bob.id].sort()]));

    const seen = (await read(bob.token)).people;
    expect(seen.map((p: { username: string }) => p.username)).toEqual(["bob", "alice"]);
    expect(seen[1]).toMatchObject({ mine: false, entries: [{ id, note: "Zomato", amount: 450_00 }] });
    expect((await read(carol.token)).people).toHaveLength(1);
    // Two people's earlier months are not mixed.
    await add(alice.token, entry("income", 100_00, "salary", before));
    await add(bob.token, entry("expense", 30_00, "food", before));
    expect((await read(bob.token)).people.map((p: { opening: number }) => p.opening)).toEqual([-30_00, 100_00]);

    expect((await req(bob.token, "PUT", `/finance/entries/${id}`, entry("expense", 1, "food"))).statusCode).toBe(404);
    await req(bob.token, "DELETE", `/finance/entries/${id}`);
    expect((await read(alice.token)).people[0].entries).toMatchObject([{ id, amount: 450_00 }]);
    expect((await app.inject({ method: "GET", url: `/api/v1/finance/${month}` })).statusCode).toBe(401);
  });

  it("refuses what it does not know", async () => {
    const alice = await login("alice");
    const far = new Date(Date.now() + 3 * 86_400_000).toISOString().slice(0, 10);
    for (const bad of [
      entry("loan", 100, "food"),
      entry("income", 100, "food"),
      entry("expense", 0, "food"),
      entry("expense", 1.5, "food"),
      entry("expense", 2_000_000_001, "food"),
      entry("expense", 100, "food", "2026-02-30"),
      entry("expense", 100, "food", far),
      entry("expense", 100, "food", "1999-01-01"),
      entry("expense", 100, "food", today, "x".repeat(61)),
      { ...entry("expense", 100, "food"), userId: alice.id },
    ]) {
      expect((await req(alice.token, "PUT", `/finance/entries/${randomUUID()}`, bad)).statusCode).toBe(400);
    }
    for (const m of ["2026-13", "2126-01", "1999-01"]) expect((await req(alice.token, "GET", `/finance/${m}`)).statusCode).toBe(400);
    expect((await req(alice.token, "PUT", "/finance/goal", { goal: -5 })).statusCode).toBe(400);
  });

  it("gives AI tips when asked, without the name, a few times a day", async () => {
    const alice = await login("alice");
    const tips = () => req(alice.token, "POST", `/finance/${month}/tips`);
    expect((await tips()).json().error.code).toBe("AI_UNAVAILABLE");
    await ai.save("gemini", "", KEY, admin);
    expect((await tips()).statusCode).toBe(409); // Nothing in the month yet.
    await add(alice.token, entry("income", 50_000_00, "salary"));
    await add(alice.token, entry("expense", 450_00, "eatingout", today, "Zomato"));
    expect((await read(alice.token)).ai).toEqual({ company: "Google", left: TIPS_PER_DAY });

    expect((await tips()).statusCode).toBe(204);
    expect(asked[0]).toMatchObject({ provider: "gemini", model: "gemini-3.8-flash", key: KEY });
    const sent = JSON.parse(asked[0]!.prompt);
    expect(sent).toMatchObject({ month, totals: { income: 50_000, expenses: 450, saved: 49_550 } });
    expect(sent.entries).toContainEqual({ day: today, kind: "expense", category: "eatingout", rupees: 450, note: "Zomato" });
    expect(asked[0]!.system + asked[0]!.prompt).not.toContain("alice");
    let now = await read(alice.token);
    expect(now.people[0].tips).toMatchObject({ summary: "Accha mahina.", tips: [{ title: "Bahar khana", detail: "Kam karein.", saves: 1500_00 }] });
    expect(now.ai.left).toBe(TIPS_PER_DAY - 1);

    // A failure is told without its cause, keeps the old tips and does not count.
    answer = async () => Promise.reject(new AiError("key", 401));
    const failed = await tips();
    expect([failed.statusCode, failed.json().error.code]).toEqual([503, "AI_UNAVAILABLE"]);
    now = await read(alice.token);
    expect([now.ai.left, now.people[0].tips.summary]).toEqual([TIPS_PER_DAY - 1, "Accha mahina."]);

    answer = async () => good;
    const codes = (await Promise.all(Array.from({ length: TIPS_PER_DAY + 1 }, tips))).map((r) => r.statusCode).sort();
    expect(codes).toEqual([...Array(TIPS_PER_DAY - 1).fill(204), 429, 429]);
    expect((await read(alice.token)).ai.left).toBe(0);
    // A new day.
    await database.prisma.financePlan.update({ where: { userId: alice.id }, data: { tipsDay: new Date(Date.now() - 86_400_000) } });
    expect((await read(alice.token)).ai.left).toBe(TIPS_PER_DAY);

    const log = logs.lines.join("");
    expect(log).toContain("ai request failed");
    expect(log).not.toMatch(/Zomato|sk-test|Accha/);
  });

  it("keeps the companies' keys encrypted and uses one at a time", async () => {
    await expect(ai.save("claude", "", "", admin)).rejects.toMatchObject({ statusCode: 400 });
    await expect(ai.save("claude", "bad model/..", KEY, admin)).rejects.toMatchObject({ statusCode: 400 });
    await expect(ai.save("other", "", KEY, admin)).rejects.toMatchObject({ statusCode: 400 });
    await ai.save("claude", "", KEY, admin);
    await ai.save("openai", "gpt-6-luna", "sk-other-0123456789-ABCD", admin);
    expect(await ai.list()).toEqual([
      { provider: "claude", model: "claude-opus-5-6", keyHint: "WXYZ", active: true },
      { provider: "openai", model: "gpt-6-luna", keyHint: "ABCD", active: false },
      { provider: "gemini", model: "gemini-3.8-flash", keyHint: null, active: false },
    ]);
    const row = await database.prisma.aiProvider.findUniqueOrThrow({ where: { provider: "claude" } });
    expect(Buffer.from(row.keyEnc).toString("latin1")).not.toContain("sk-test");

    // A new model keeps the key.
    await ai.save("claude", "claude-sonnet-5-6", "", admin);
    expect(await ai.test("claude")).toBeNull();
    expect(asked.at(-1)).toMatchObject({ provider: "claude", model: "claude-sonnet-5-6", key: KEY });
    answer = async () => Promise.reject(new AiError("key", 401));
    expect(await ai.test("claude")).toBe("The company refused the API key. (HTTP 401)");
    expect(await ai.test("gemini")).toBe("Save its API key first.");

    await ai.use("openai", admin);
    expect(await ai.current()).toEqual({ provider: "openai", company: "OpenAI" });
    await expect(ai.use("gemini", admin)).rejects.toMatchObject({ statusCode: 400 });
    await ai.remove("openai", admin);
    expect(await ai.current()).toBeNull();
    const events = await database.prisma.auditEvent.findMany({ where: { action: { startsWith: "admin.ai_" } }, orderBy: { id: "asc" } });
    expect(events.map((e) => e.action)).toEqual(["admin.ai_saved", "admin.ai_saved", "admin.ai_saved", "admin.ai_used", "admin.ai_removed"]);
    expect(JSON.stringify(events.map((e) => e.metadata))).not.toMatch(/sk-|WXYZ/);
  });

  it("offers the owner's own AI server only where there is one, and sends it a short month (D-43)", async () => {
    await expect(ai.save("local", "", KEY, admin)).rejects.toMatchObject({ statusCode: 400 });
    const own = new AiService(database.prisma, config.ADMIN_TOTP_ENC_KEY!, async (r) => (asked.push(r), good), () => {}, true);
    expect((await own.list()).at(-1)).toEqual({ provider: "local", model: "qwen3-fast:latest", keyHint: null, active: false, think: false });
    await own.save("local", "", KEY, admin);
    await own.use("local", admin);
    expect(await own.current()).toEqual({ provider: "local", company: "the app's own AI server" });
    await own.ask("SYS", { full: "FULL", short: "SHORT" });
    expect(asked.at(-1)).toMatchObject({ provider: "local", model: "qwen3-fast:latest", key: KEY, prompt: "SHORT", think: false });
    // Thinking first is switched on and off without the key, and only for the local AI.
    await own.save("local", "", "", admin, true);
    expect((await own.list()).at(-1)).toMatchObject({ think: true, active: true, keyHint: "WXYZ" });
    expect(await own.test("local")).toBeNull();
    expect(asked.at(-1)).toMatchObject({ provider: "local", think: true });
    await own.save("local", "", "", admin);
    expect((await own.list()).at(-1)).toMatchObject({ think: false });
    await own.save("claude", "", KEY, admin, true);
    expect((await database.prisma.aiProvider.findUniqueOrThrow({ where: { provider: "claude" } })).think).toBe(false);
    // Without LOCAL_AI_URL a saved choice is not used.
    expect(await ai.current()).toBeNull();
    expect((await ai.list()).map((p) => p.provider)).not.toContain("local");
  });
});
