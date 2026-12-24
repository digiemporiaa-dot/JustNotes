import { randomUUID } from "node:crypto";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { AiError, type AiRequest, type AiTips } from "../src/ai/client.js";
import { AiService } from "../src/ai/service.js";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { FinanceService } from "../src/finance/service.js";
import { ADVICE_PER_DAY, LOANS_MAX, LoanService } from "../src/loans/service.js";
import { dueAfter, owed } from "../src/loans/plan.js";
import { captureLogs, resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

const KEY = "sk-test-0123456789-WXYZ";

describe.skipIf(!TEST_DB_URL)("loans and EMIs (PostgreSQL)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  let database: PrismaDatabase;
  let auth: AuthService;
  let app: FastifyInstance;
  let loans: LoanService;
  let clock: Date | null = null;
  let ai: AiService;
  let ip = 0;
  let signals: string[][] = [];
  let asked: AiRequest[] = [];
  let answer: () => Promise<AiTips>;
  let logs: ReturnType<typeof captureLogs>;
  const good: AiTips = { summary: "Aap 2027 mein free honge.", tips: [{ title: "Card pehle", detail: "Sabse mehnga hai.", savesRupees: 3000 }] };
  const dayFrom = (n: number) => new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10);
  const today = dayFrom(0);
  const due = dayFrom(3);
  const monthsAgo = (n: number) => new Date(Date.UTC(Number(today.slice(0, 4)), Number(today.slice(5, 7)) - 1 - n, 10)).toISOString().slice(0, 10);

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
    clock = null;
    answer = async () => good;
    logs = captureLogs(config);
    ai = new AiService(database.prisma, config.ADMIN_TOTP_ENC_KEY!, async (r) => (asked.push(r), answer()));
    const finance = new FinanceService(database.prisma, ai, { publish: (ids, e) => void (e.type === "finance.changed" && signals.push([...ids].sort())) });
    loans = new LoanService(database.prisma, ai, finance, () => clock ?? new Date());
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth,
      finance,
      loans,
      logger: logs.logger,
    });
    await app.ready();
  });
  afterEach(async () => {
    await app.close();
  });

  async function login(username: string) {
    const { user, temporaryPassword } = await auth.createUser(username, { type: "system", id: null });
    const remoteAddress = `203.0.116.${++ip % 250}`;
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
  const req = (token: string, method: "GET" | "PUT" | "DELETE" | "POST", url: string, payload?: object) =>
    app.inject({ method, url: `/api/v1${url}`, headers: { authorization: `Bearer ${token}` }, ...(payload ? { payload } : {}) });
  const read = async (token: string) => (await req(token, "GET", "/loans")).json();
  const month = async (token: string) => (await req(token, "GET", `/finance/${today.slice(0, 7)}`)).json().people;
  const loan = (over: object = {}) => ({ name: "HDFC bike", kind: "bike", emi: 5_000_00, rate: 1200, tenure: 24, paid: 4, nextDue: due, ...over });
  const add = async (token: string, l: object = loan(), id: string = randomUUID()) => {
    expect((await req(token, "PUT", `/loans/${id}`, l)).statusCode).toBe(204);
    return id;
  };
  const pay = (token: string, id: string, p: object) => req(token, "POST", `/loans/${id}/payments`, { id: randomUUID(), kind: "emi", day: today, finance: true, ...p });

  it("keeps loans with their EMI day, tenure and what is left", async () => {
    const alice = await login("alice");
    expect(await read(alice.token)).toEqual({ ai: null, loans: [], income: null, financeIncome: null, expenses: null, emis: 0, extra: 0, pace: null, faster: null, first: null, advice: null });
    const id = await add(alice.token, loan({ name: "  HDFC bike " }));
    const balance = owed(5_000_00, 1200, 20);
    let view = await read(alice.token);
    expect(view.loans).toEqual([{ id, name: "HDFC bike", kind: "bike", emi: 5_000_00, rate: 1200, tenure: 24, paid: 4, left: 20, balance, nextAmount: 5_000_00, nextDue: due, dueDay: Number(due.slice(8)), auto: true, payments: [] }]);
    expect(view).toMatchObject({ emis: 5_000_00, first: id, pace: { months: expect.any(Number) } });

    // Only the name changed: the exact balance stays, also after an extra payment.
    expect((await pay(alice.token, id, { kind: "extra", amount: 7_777_00 })).statusCode).toBe(204);
    view = await read(alice.token);
    const { tenure, paid } = view.loans[0];
    expect(tenure).toBeLessThan(24);
    await add(alice.token, loan({ name: "Bike", tenure, paid }), id);
    expect((await read(alice.token)).loans[0]).toMatchObject({ name: "Bike", balance: balance - 7_777_00, tenure });
    // New numbers start it again.
    await add(alice.token, loan({ rate: null, tenure: 10, paid: 0 }), id);
    expect((await read(alice.token)).loans[0]).toMatchObject({ rate: null, balance: 50_000_00, left: 10 });
    for (let i = 0; i < 2; i++) expect((await req(alice.token, "DELETE", `/loans/${id}`)).statusCode).toBe(204);
    expect((await read(alice.token)).loans).toEqual([]);
  });

  it("counts a paid EMI once, notes the expense without the loan's name, and takes it back", async () => {
    const alice = await login("alice");
    const id = await add(alice.token, loan({ tenure: 6, paid: 4 }));
    const payment = randomUUID();
    for (let i = 0; i < 2; i++) expect((await pay(alice.token, id, { id: payment, due })).statusCode).toBe(204);
    // Tapped on another screen that still showed the old day.
    expect((await pay(alice.token, id, { due })).statusCode).toBe(409);
    let l = (await read(alice.token)).loans[0];
    const next = dueAfter(due, Number(due.slice(8)));
    expect(l).toMatchObject({ paid: 5, left: 1, tenure: 6, nextDue: next, payments: [{ id: payment, kind: "emi", due, day: today, amount: 5_000_00 }] });
    const entries = (await month(alice.token))[0].entries;
    expect(entries).toEqual([{ id: payment, day: today, kind: "expense", amount: 5_000_00, category: "loan", note: "EMI" }]);
    await vi.waitFor(() => expect(signals).toEqual([[alice.id]]));

    // The last one finishes the loan; it is not added to finance this time.
    const last = randomUUID();
    expect((await pay(alice.token, id, { id: last, due: next, finance: false })).statusCode).toBe(204);
    let view = await read(alice.token);
    expect(view.loans[0]).toMatchObject({ paid: 6, left: 0, balance: 0, nextDue: null, nextAmount: null });
    expect(view).toMatchObject({ emis: 0, pace: null, first: null });
    expect((await month(alice.token))[0].entries).toHaveLength(1);
    expect((await pay(alice.token, id, { due: next })).statusCode).toBe(409);

    // Only the newest can be taken back, in turn.
    const undo = (p: string) => req(alice.token, "DELETE", `/loans/${id}/payments/${p}`);
    expect((await undo(payment)).statusCode).toBe(409);
    for (let i = 0; i < 2; i++) expect((await undo(last)).statusCode).toBe(204);
    expect((await undo(payment)).statusCode).toBe(204);
    view = await read(alice.token);
    l = view.loans[0];
    expect(l).toMatchObject({ paid: 4, left: 2, balance: owed(5_000_00, 1200, 2), nextDue: due, payments: [] });
    expect((await month(alice.token))[0].entries).toEqual([]);
  });

  const entries = (id: string) => database.prisma.financeEntry.findMany({ where: { userId: id }, orderBy: { day: "asc" }, select: { day: true, amount: true, category: true, note: true } });
  const at = (iso: string) => (clock = new Date(iso));

  it("adds each EMI to the expenses of its month by itself", async () => {
    const alice = await login("alice");
    at("2027-01-10T12:00:00Z");
    const id = await add(alice.token, loan({ tenure: 6, paid: 3, nextDue: "2027-01-31" }));
    signals = [];
    // Not before 9:30 in India on the day, when the phone has reminded.
    at("2027-01-31T03:59:00Z");
    expect(await loans.settle()).toBe(0);
    at("2027-01-31T04:00:00Z");
    // Two runs at once add it once.
    expect((await Promise.all([loans.settle(), loans.settle()])).sort()).toEqual([0, 1]);
    expect(await loans.settle()).toBe(0);
    await vi.waitFor(() => expect(signals).toEqual([[alice.id]]));
    expect((await read(alice.token)).loans[0]).toMatchObject({ paid: 4, left: 2, nextDue: "2027-02-28", payments: [{ kind: "emi", due: "2027-01-31", day: "2027-01-31", amount: 5_000_00 }] });

    // Paid by hand before its day: not added again.
    at("2027-02-20T12:00:00Z");
    expect((await pay(alice.token, id, { due: "2027-02-28", day: "2027-02-20" })).statusCode).toBe(204);
    at("2027-03-01T12:00:00Z");
    expect(await loans.settle()).toBe(0);
    // The server was off on the last day; the EMI still lands in its own month, and then it is over.
    at("2027-05-02T12:00:00Z");
    expect(await loans.settle()).toBe(1);
    expect((await read(alice.token)).loans[0]).toMatchObject({ paid: 6, left: 0 });
    // Two months caught up at once are taken back newest first.
    const two = await add(alice.token, loan({ name: "Two", nextDue: "2027-05-20" }));
    at("2027-06-25T12:00:00Z");
    expect(await loans.settle()).toBe(2);
    const paid = (await read(alice.token)).loans.find((l: { id: string }) => l.id === two).payments;
    expect(paid.map((p: { due: string }) => p.due)).toEqual(["2027-06-20", "2027-05-20"]);
    for (const p of paid) expect((await req(alice.token, "DELETE", `/loans/${two}/payments/${p.id}`)).statusCode).toBe(204);
    expect(await loans.settle()).toBe(0);
    expect((await entries(alice.id)).map((e) => [e.day.toISOString().slice(0, 10), e.amount, e.category, e.note])).toEqual([
      ["2027-01-31", 5_000_00, "loan", "EMI"],
      ["2027-02-20", 5_000_00, "loan", "EMI"],
      ["2027-03-31", expect.any(Number), "loan", "EMI"],
    ]);
  });

  it("leaves an EMI taken back and loans without it to the user", async () => {
    const alice = await login("alice");
    at("2027-01-10T12:00:00Z");
    const body = loan({ nextDue: "2027-01-15" });
    const id = await add(alice.token, body);
    at("2027-01-15T12:00:00Z");
    expect(await loans.settle()).toBe(1);
    // It bounced: taken back, it does not come again until marked by hand.
    const payment = (await read(alice.token)).loans[0].payments[0].id;
    expect((await req(alice.token, "DELETE", `/loans/${id}/payments/${payment}`)).statusCode).toBe(204);
    at("2027-01-16T12:00:00Z");
    expect(await loans.settle()).toBe(0);
    // Renaming it does not bring it back either.
    await add(alice.token, { ...body, name: "Bike" }, id);
    expect(await entries(alice.id)).toEqual([]);
    expect((await pay(alice.token, id, { due: "2027-01-15", day: "2027-01-16" })).statusCode).toBe(204);
    at("2027-02-15T12:00:00Z");
    expect(await loans.settle()).toBe(1);
    expect(await entries(alice.id)).toHaveLength(2);

    // Saved from a form opened before that: not added a second time.
    await add(alice.token, loan({ nextDue: "2027-02-15", paid: 5, tenure: 24 }), id);
    expect(await loans.settle()).toBe(0);
    await req(alice.token, "DELETE", `/loans/${id}`);

    // Switched off, and kept off by an app that does not know the switch.
    const off = await add(alice.token, loan({ nextDue: "2027-02-16", auto: false }));
    await add(alice.token, loan({ nextDue: "2027-02-16", name: "Off" }), off);
    // Due today: added at once.
    await add(alice.token, loan({ emi: 6_000_00, nextDue: "2027-02-15" }));
    expect(await entries(alice.id)).toHaveLength(3);
    at("2027-02-20T12:00:00Z");
    expect(await loans.settle()).toBe(0);
    const view = (await read(alice.token)).loans as { id: string; auto: boolean; nextDue: string }[];
    expect(view.find((l) => l.id === off)).toMatchObject({ auto: false, nextDue: "2027-02-16" });
  });

  it("catches up EMIs missed before the loan was here, each in its own month, and keeps going", async () => {
    const alice = await login("alice");
    at("2027-02-15T12:00:00Z");
    const id = await add(alice.token, loan({ tenure: 24, paid: 4, nextDue: "2027-01-05" }));
    const days = async () => (await entries(alice.id)).map((e) => e.day.toISOString().slice(0, 10));
    expect(await days()).toEqual(["2027-01-05", "2027-02-05"]);
    at("2027-03-05T12:00:00Z");
    expect(await loans.settle()).toBe(1);
    expect(await loans.settle()).toBe(0);
    expect(await days()).toEqual(["2027-01-05", "2027-02-05", "2027-03-05"]);
    expect((await read(alice.token)).loans[0]).toMatchObject({ id, paid: 7, left: 17, nextDue: "2027-04-05" });
  });

  it("uses an EMI already noted by hand in that month instead of adding it again", async () => {
    const alice = await login("alice");
    at("2027-02-15T12:00:00Z");
    const note = (day: string, over: object = {}) =>
      database.prisma.financeEntry.create({ data: { id: randomUUID(), userId: alice.id, day: new Date(`${day}T00:00:00Z`), kind: "expense", amount: 5_000_00, category: "loan", note: "Bike EMI", ...over } });
    const typed = await note("2027-01-07");
    // Neither another amount nor another category is this EMI.
    await note("2027-02-06", { amount: 4_000_00 });
    await note("2027-02-06", { category: "food" });
    const id = await add(alice.token, loan({ nextDue: "2027-01-05" }));
    expect(await entries(alice.id)).toHaveLength(4);
    const paid = (await read(alice.token)).loans[0];
    expect(paid).toMatchObject({ id, paid: 6, nextDue: "2027-03-05" });
    expect(paid.payments[1]).toMatchObject({ due: "2027-01-05", day: "2027-01-07" });
    // One noted EMI stands for one loan: a second loan with the same EMI gets its own.
    await add(alice.token, loan({ name: "Two", nextDue: "2027-01-05" }));
    expect(await entries(alice.id)).toHaveLength(6);

    // Taken back: the expense the app added goes, the one the user typed stays.
    const typedLeft = () => database.prisma.financeEntry.count({ where: { id: typed.id } });
    for (const p of paid.payments) expect((await req(alice.token, "DELETE", `/loans/${id}/payments/${p.id}`)).statusCode).toBe(204);
    expect((await read(alice.token)).loans[0]).toMatchObject({ paid: 4, nextDue: "2027-01-05" });
    expect(await entries(alice.id)).toHaveLength(5);
    expect(await typedLeft()).toBe(1);
    // Paid again by hand: still one expense for it, and it still stays.
    const again = randomUUID();
    expect((await pay(alice.token, id, { id: again, due: "2027-01-05", day: "2027-02-15" })).statusCode).toBe(204);
    expect(await entries(alice.id)).toHaveLength(5);
    expect((await req(alice.token, "DELETE", `/loans/${id}/payments/${again}`)).statusCode).toBe(204);
    expect(await typedLeft()).toBe(1);
  });

  it("lets two taps at the same moment pay one EMI", async () => {
    const alice = await login("alice");
    const id = await add(alice.token);
    const codes = (await Promise.all([1, 2, 3].map(() => pay(alice.token, id, { due })))).map((r) => r.statusCode).sort();
    expect(codes).toEqual([204, 409, 409]);
    expect((await read(alice.token)).loans[0].paid).toBe(5);
    expect((await month(alice.token))[0].entries).toHaveLength(1);
  });

  it("is seen and changed by nobody else, not even a connected person", async () => {
    const [alice, bob] = [await login("alice"), await login("bob")];
    const [userAId, userBId] = [alice.id, bob.id].sort() as [string, string];
    await database.prisma.connection.create({ data: { userAId, userBId } });
    const id = await add(alice.token);
    const payment = randomUUID();
    await pay(alice.token, id, { id: payment, due });
    await req(alice.token, "PUT", "/loan-plan", { income: 80_000_00, extra: 1_000_00 });
    expect(await read(bob.token)).toMatchObject({ loans: [], income: null, extra: 0 });
    expect((await req(bob.token, "PUT", `/loans/${id}`, loan())).statusCode).toBe(404);
    expect((await pay(bob.token, id, { due })).statusCode).toBe(404);
    expect((await req(bob.token, "DELETE", `/loans/${id}/payments/${payment}`)).statusCode).toBe(404);
    await req(bob.token, "DELETE", `/loans/${id}`);
    expect((await read(alice.token)).loans).toHaveLength(1);
    // What Bob sees of it is the expense in Alice's month, without the loan's name.
    const seen = JSON.stringify((await month(bob.token))[1]);
    expect(seen).toContain('"category":"loan"');
    expect(seen).not.toContain("HDFC");
    expect((await app.inject({ method: "GET", url: "/api/v1/loans" })).statusCode).toBe(401);
    expect(logs.lines.join("")).not.toContain("HDFC");
  });

  it("plans with the income typed or the usual month of finance", async () => {
    const alice = await login("alice");
    const entry = (day: string, kind: string, amount: number, category: string) => database.prisma.financeEntry.create({ data: { id: randomUUID(), userId: alice.id, day: new Date(`${day}T00:00:00Z`), kind, amount, category } });
    await entry(today, "income", 9_000_00, "gift");
    expect((await read(alice.token)).financeIncome).toBe(9_000_00);
    // Full months count instead of the one in progress; EMIs are not counted twice.
    await entry(monthsAgo(1), "income", 60_000_00, "salary");
    await entry(monthsAgo(2), "income", 50_000_00, "salary");
    await entry(monthsAgo(1), "expense", 20_000_00, "rent");
    await entry(monthsAgo(2), "expense", 30_000_00, "food");
    await entry(monthsAgo(1), "expense", 5_000_00, "loan");
    expect(await read(alice.token)).toMatchObject({ financeIncome: 55_000_00, expenses: 25_000_00, income: null });

    await add(alice.token, loan({ name: "Home", kind: "home", emi: 20_000_00, rate: 850, tenure: 120, paid: 0 }));
    const card = await add(alice.token, loan({ name: "Card", kind: "card", emi: 3_000_00, rate: 3600, tenure: 24, paid: 0 }));
    expect((await req(alice.token, "PUT", "/loan-plan", { income: 70_000_00, extra: 5_000_00 })).statusCode).toBe(204);
    const view = await read(alice.token);
    expect(view).toMatchObject({ income: 70_000_00, extra: 5_000_00, emis: 23_000_00, first: card });
    expect(view.faster.months).toBeLessThan(view.pace.months);
    expect(view.faster.interest).toBeLessThan(view.pace.interest);
  });

  it("refuses what it does not know", async () => {
    const alice = await login("alice");
    for (const bad of [
      { name: "  " }, { name: "x".repeat(41) }, { kind: "yacht" }, { emi: 0 }, { emi: 1.5 }, { emi: 2_000_000_001 }, { rate: -1 }, { rate: 6001 },
      { tenure: 0 }, { tenure: 481 }, { paid: 24 }, { paid: -1 }, { nextDue: "2027-02-30" }, { nextDue: "1999-01-01" }, { nextDue: "2099-01-01" },
      // No loan is like this: the interest alone is the EMI.
      { emi: 1_00, rate: 6000, tenure: 480, paid: 0 },
      { userId: alice.id },
    ])
      expect((await req(alice.token, "PUT", `/loans/${randomUUID()}`, loan(bad))).statusCode, JSON.stringify(bad)).toBe(400);
    const id = await add(alice.token);
    for (const bad of [{ kind: "extra" }, { kind: "extra", amount: 0 }, { due, day: dayFrom(5) }, { kind: "late", due }]) expect((await pay(alice.token, id, bad)).statusCode, JSON.stringify(bad)).toBe(400);
    expect((await pay(alice.token, id, {})).statusCode).toBe(409);
    for (const bad of [{ income: 0, extra: 0 }, { income: null, extra: -1 }, { extra: 1 }]) expect((await req(alice.token, "PUT", "/loan-plan", bad)).statusCode).toBe(400);
    for (let i = 1; i < LOANS_MAX; i++) await add(alice.token);
    expect((await req(alice.token, "PUT", `/loans/${randomUUID()}`, loan())).statusCode).toBe(409);
  });

  it("gives an AI plan when asked, without the name, a few times a day", async () => {
    const alice = await login("alice");
    const ask = () => req(alice.token, "POST", "/loan-plan/advice");
    expect((await ask()).json().error.code).toBe("AI_UNAVAILABLE");
    await ai.save("claude", "", KEY, randomUUID());
    expect((await ask()).statusCode).toBe(409); // No loans yet.
    await add(alice.token);
    await req(alice.token, "PUT", "/loan-plan", { income: 60_000_00, extra: 2_000_00 });
    await database.prisma.financeEntry.create({ data: { id: randomUUID(), userId: alice.id, day: new Date(`${today}T00:00:00Z`), kind: "expense", amount: 900_00, category: "eatingout", note: "Zomato" } });

    expect((await ask()).statusCode).toBe(204);
    const sent = JSON.parse(asked[0]!.prompt);
    expect(sent).toMatchObject({ monthlyIncome: 60_000, monthlyExpensesWithoutEmis: 900, expensesByCategory: { eatingout: 900 }, allEmis: 5_000, leftEachMonth: 54_100, loans: [{ name: "HDFC bike", interestRatePercent: 12, emisPaid: 4, emisLeft: 20 }], withExtra: { extraEachMonth: 2_000, payFirst: "HDFC bike" } });
    expect(sent.withExtra.monthsFromNow).toBeLessThan(sent.withEmisOnly.monthsFromNow);
    expect(asked[0]!.system + asked[0]!.prompt).not.toMatch(/alice|Zomato/);
    let view = await read(alice.token);
    expect(view.advice).toMatchObject({ summary: good.summary, tips: [{ title: "Card pehle", detail: "Sabse mehnga hai.", saves: 3000_00 }] });
    expect(view.ai).toEqual({ company: "Anthropic", left: ADVICE_PER_DAY - 1 });

    // A failure keeps the old plan and does not count.
    answer = async () => Promise.reject(new AiError("limit", 429));
    expect((await ask()).statusCode).toBe(503);
    view = await read(alice.token);
    expect([view.ai.left, view.advice.summary]).toEqual([ADVICE_PER_DAY - 1, good.summary]);
    answer = async () => good;
    const codes = (await Promise.all(Array.from({ length: ADVICE_PER_DAY + 1 }, ask))).map((r) => r.statusCode).sort();
    expect(codes).toEqual([...Array(ADVICE_PER_DAY - 1).fill(204), 429, 429]);
    await database.prisma.loanPlan.update({ where: { userId: alice.id }, data: { askedDay: new Date(Date.now() - 86_400_000) } });
    expect((await read(alice.token)).ai.left).toBe(ADVICE_PER_DAY);
    expect(logs.lines.join("")).not.toMatch(/HDFC|sk-test|Card pehle/);
  });
});
