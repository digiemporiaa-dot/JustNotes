import { randomUUID } from "node:crypto";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { RetentionService } from "../src/retention/service.js";
import { WellnessService } from "../src/wellness/service.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

describe.skipIf(!TEST_DB_URL)("water and medicine reminders (PostgreSQL)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  let database: PrismaDatabase;
  let auth: AuthService;
  let app: FastifyInstance;
  let ip = 0;
  let signals: string[][] = [];
  let pushes: [string, unknown][] = [];
  const today = new Date().toISOString().slice(0, 10);
  const shift = (days: number) => new Date(Date.now() + days * 86_400_000).toISOString().slice(0, 10);

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }));
  });
  afterAll(async () => {
    await database.close();
  });
  beforeEach(async () => {
    await resetDatabase(database.prisma);
    signals = [];
    pushes = [];
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth,
      wellness: new WellnessService(database.prisma, { publish: (ids, e) => void (e.type === "wellness.changed" && signals.push([...ids].sort())) }, undefined, {
        notifyUser: async (id, payload) => void pushes.push([id, payload]),
      }),
      logger: false,
    });
    await app.ready();
  });
  afterEach(async () => {
    await app.close();
  });

  async function login(username: string) {
    const { user, temporaryPassword } = await auth.createUser(username, { type: "system", id: null });
    const remoteAddress = `203.0.114.${++ip % 250}`;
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
  const req = (token: string, method: "GET" | "PUT" | "DELETE", url: string, payload?: object) =>
    app.inject({ method, url: `/api/v1${url}`, headers: { authorization: `Bearer ${token}` }, ...(payload ? { payload } : {}) });
  const people = async (token: string, day = today) => (await req(token, "GET", `/wellness?day=${day}`)).json().people;
  const plan = { enabled: true, goal: 10, startMinute: 420, endMinute: 1320, intervalMinutes: 90 };

  it("keeps the water plan and counts each glass once", async () => {
    const alice = await login("alice");
    expect((await people(alice.token))[0].water).toEqual({ enabled: false, goal: 8, startMinute: 480, endMinute: 1320, intervalMinutes: 120, drinks: [] });
    expect((await req(alice.token, "PUT", "/wellness/water", plan)).statusCode).toBe(204);
    const glass = randomUUID();
    for (let i = 0; i < 2; i++) expect((await req(alice.token, "PUT", `/wellness/water/drinks/${glass}`, { day: today })).statusCode).toBe(204);
    await req(alice.token, "PUT", `/wellness/water/drinks/${randomUUID()}`, { day: today });
    let mine = (await people(alice.token))[0];
    expect(mine.water).toMatchObject(plan);
    expect(mine.water.drinks).toHaveLength(2);
    expect((await people(alice.token, shift(-1)))[0].water.drinks).toHaveLength(0);
    await req(alice.token, "DELETE", `/wellness/water/drinks/${glass}`);
    mine = (await people(alice.token))[0];
    expect(mine.water.drinks).toHaveLength(1);
  });

  it("keeps medicines and their doses, and clears them again", async () => {
    const alice = await login("alice");
    const id = randomUUID();
    expect((await req(alice.token, "PUT", `/wellness/medicines/${id}`, { name: " Vitamin D ", dose: "1 tablet", times: [1260, 540, 540] })).statusCode).toBe(204);
    expect((await req(alice.token, "PUT", `/wellness/medicines/${id}/doses/${today}/540`, { status: "taken" })).statusCode).toBe(204);
    await req(alice.token, "PUT", `/wellness/medicines/${id}/doses/${today}/1260`, { status: "taken" });
    await req(alice.token, "PUT", `/wellness/medicines/${id}/doses/${today}/1260`, { status: "skipped" });
    let m = (await people(alice.token))[0].medicines[0];
    expect(m).toMatchObject({ id, name: "Vitamin D", dose: "1 tablet", times: [540, 1260] });
    expect(m.doses.map((d: { minute: number; status: string }) => [d.minute, d.status])).toEqual([[540, "taken"], [1260, "skipped"]]);
    await req(alice.token, "DELETE", `/wellness/medicines/${id}/doses/${today}/1260`);
    await req(alice.token, "PUT", `/wellness/medicines/${id}`, { name: "Vitamin D3", dose: "", times: [540] });
    m = (await people(alice.token))[0].medicines[0];
    expect(m).toMatchObject({ name: "Vitamin D3", dose: "", times: [540] });
    expect(m.doses).toHaveLength(1);
    expect((await req(alice.token, "DELETE", `/wellness/medicines/${id}`)).statusCode).toBe(204);
    expect((await people(alice.token))[0].medicines).toEqual([]);
  });

  it("shows them to connected people only, who cannot change them, and signals both", async () => {
    const [alice, bob, eve] = [await login("alice"), await login("bob"), await login("eve")];
    await connect(alice.id, bob.id);
    const id = randomUUID();
    const glass = randomUUID();
    await req(alice.token, "PUT", `/wellness/medicines/${id}`, { name: "Iron", dose: "", times: [600] });
    await req(alice.token, "PUT", `/wellness/water/drinks/${glass}`, { day: today });
    await vi.waitFor(() => expect(signals).toEqual([[alice.id, bob.id].sort(), [alice.id, bob.id].sort()]));

    const seen = await people(bob.token);
    expect(seen.map((p: { username: string; mine: boolean }) => [p.username, p.mine])).toEqual([["bob", true], ["alice", false]]);
    expect(seen[1].medicines[0].name).toBe("Iron");
    expect(seen[1].water.drinks).toHaveLength(1);
    expect((await people(eve.token)).map((p: { username: string }) => p.username)).toEqual(["eve"]);

    expect((await req(bob.token, "PUT", `/wellness/medicines/${id}`, { name: "x", dose: "", times: [1] })).statusCode).toBe(404);
    expect((await req(bob.token, "PUT", `/wellness/medicines/${id}/doses/${today}/600`, { status: "taken" })).statusCode).toBe(404);
    await req(bob.token, "DELETE", `/wellness/medicines/${id}`);
    await req(bob.token, "DELETE", `/wellness/water/drinks/${glass}`);
    const still = (await people(alice.token))[0];
    expect(still.medicines).toHaveLength(1);
    expect(still.water.drinks).toHaveLength(1);
  });

  it("keeps clock alarms, shows them to connected people only, and only their user changes them", async () => {
    const [alice, bob, eve] = [await login("alice"), await login("bob"), await login("eve")];
    await connect(alice.id, bob.id);
    const id = randomUUID();
    const alarm = { minute: 390, days: 31, label: "Gym", enabled: true, sound: "nature", task: "shake", snoozeMinutes: 10 };
    expect((await req(alice.token, "PUT", `/wellness/alarms/${id}`, { ...alarm, label: " Gym " })).statusCode).toBe(204);
    expect((await people(alice.token))[0].alarms).toEqual([{ id, ...alarm }]);
    expect((await people(bob.token))[1].alarms).toEqual([{ id, ...alarm }]);
    expect(JSON.stringify(await people(eve.token))).not.toContain(id);

    expect((await req(bob.token, "PUT", `/wellness/alarms/${id}`, { ...alarm, enabled: false })).statusCode).toBe(404);
    await req(bob.token, "DELETE", `/wellness/alarms/${id}`);
    await req(alice.token, "PUT", `/wellness/alarms/${id}`, { ...alarm, enabled: false, task: "sums" });
    expect((await people(alice.token))[0].alarms).toEqual([{ id, ...alarm, enabled: false, task: "sums" }]);
    for (const bad of [{ minute: 1440 }, { days: 128 }, { sound: "loud" }, { task: "none" }, { snoozeMinutes: 31 }, { label: "x".repeat(41) }])
      expect((await req(alice.token, "PUT", `/wellness/alarms/${id}`, { ...alarm, ...bad })).statusCode, JSON.stringify(bad)).toBe(400);
    expect((await req(alice.token, "DELETE", `/wellness/alarms/${id}`)).statusCode).toBe(204);
    expect((await people(bob.token))[1].alarms).toEqual([]);
  });

  it("lets a connected person set a medicine that only the two of them see", async () => {
    const [alice, bob, carl, eve] = [await login("alice"), await login("bob"), await login("carl"), await login("eve")];
    await connect(alice.id, bob.id);
    await connect(bob.id, carl.id);
    await connect(alice.id, carl.id);
    const id = randomUUID();
    const own = randomUUID();
    const iron = { name: " Iron ", dose: "1 tablet", times: [1200, 600] };
    await req(bob.token, "PUT", `/wellness/medicines/${own}`, { name: "Own", dose: "", times: [60] });
    expect(pushes).toEqual([]);
    expect((await req(alice.token, "PUT", `/wellness/people/bob/medicines/${id}`, iron)).statusCode).toBe(204);
    // Nothing of it in the push but that there is something to read.
    expect(pushes).toEqual([[bob.id, { t: "wellness" }]]);

    const bobs = async () => (await people(bob.token))[0].medicines.find((m: { id: string }) => m.id === id);
    expect(await bobs()).toMatchObject({ name: "Iron", times: [600, 1200], setBy: { username: "alice", nickname: null } });
    const row = async (token: string) => (await people(token)).find((p: { username: string }) => p.username === "bob");
    expect((await row(alice.token)).medicines.map((m: { id: string }) => m.id)).toEqual([own, id]);
    expect((await row(alice.token)).medicines[0].setBy).toBeNull();
    expect((await row(carl.token)).medicines.map((m: { id: string }) => m.id)).toEqual([own]);
    expect(JSON.stringify(await people(carl.token))).not.toContain("Iron");
    // Not among the giver's own medicines either.
    expect((await people(alice.token))[0].medicines).toEqual([]);

    // Bob answers it and Alice sees that; only Alice changes it, not Bob, Carl or a stranger.
    expect((await req(bob.token, "PUT", `/wellness/medicines/${id}/doses/${today}/600`, { status: "taken" })).statusCode).toBe(204);
    expect((await row(alice.token)).medicines[1].doses).toMatchObject([{ minute: 600, status: "taken" }]);
    const other = { name: "x", dose: "", times: [1] };
    expect((await req(bob.token, "PUT", `/wellness/medicines/${id}`, other)).statusCode).toBe(404);
    expect((await req(carl.token, "PUT", `/wellness/people/bob/medicines/${id}`, other)).statusCode).toBe(404);
    expect((await req(alice.token, "PUT", `/wellness/people/bob/medicines/${own}`, other)).statusCode).toBe(404);
    expect((await req(alice.token, "PUT", `/wellness/medicines/${id}`, other)).statusCode).toBe(404);
    expect((await req(alice.token, "PUT", `/wellness/people/carl/medicines/${id}`, other)).statusCode).toBe(404);
    for (const who of ["eve", "alice", "nobody"])
      expect((await req(alice.token, "PUT", `/wellness/people/${who}/medicines/${randomUUID()}`, other)).statusCode, who).toBe(404);
    expect((await req(eve.token, "DELETE", `/wellness/people/bob/medicines/${id}`)).statusCode).toBe(404);
    await req(carl.token, "DELETE", `/wellness/people/bob/medicines/${id}`);
    await req(alice.token, "DELETE", `/wellness/people/bob/medicines/${own}`);
    expect((await req(alice.token, "PUT", `/wellness/people/bob/medicines/${id}`, { ...iron, times: [700] })).statusCode).toBe(204);
    expect(await bobs()).toMatchObject({ times: [700] });

    // Either of the two removes it.
    expect((await req(alice.token, "DELETE", `/wellness/people/bob/medicines/${id}`)).statusCode).toBe(204);
    expect(await bobs()).toBeUndefined();
    await req(alice.token, "PUT", `/wellness/people/bob/medicines/${id}`, iron);
    expect((await req(bob.token, "DELETE", `/wellness/medicines/${id}`)).statusCode).toBe(204);
    expect(await bobs()).toBeUndefined();
    expect((await people(bob.token))[0].medicines).toHaveLength(1);
  });

  it("lets a connected person set water reminders beside the user's own", async () => {
    const [alice, bob, carl] = [await login("alice"), await login("bob"), await login("carl")];
    await connect(alice.id, bob.id);
    await connect(bob.id, carl.id);
    const given = { goal: 6, startMinute: 540, endMinute: 1200, intervalMinutes: 60 };
    await req(bob.token, "PUT", "/wellness/water", plan);
    expect((await req(alice.token, "PUT", "/wellness/people/bob/water", given)).statusCode).toBe(204);
    expect((await req(carl.token, "PUT", "/wellness/people/bob/water", { ...given, goal: 7 })).statusCode).toBe(204);
    expect(pushes).toEqual([[bob.id, { t: "wellness" }], [bob.id, { t: "wellness" }]]);
    const mine = (await people(bob.token))[0];
    expect(mine.water).toMatchObject(plan);
    expect(mine.givenWater.map((g: { goal: number; setBy: { username: string } }) => [g.setBy.username, g.goal]).sort()).toEqual([["alice", 6], ["carl", 7]]);
    expect((await people(alice.token))[1].givenWater).toEqual([{ ...given, setBy: { username: "alice", nickname: null } }]);
    expect((await people(alice.token))[0].givenWater).toEqual([]);

    await req(alice.token, "PUT", "/wellness/people/bob/water", { ...given, goal: 9 });
    expect((await people(alice.token))[1].givenWater[0].goal).toBe(9);
    expect((await req(alice.token, "PUT", "/wellness/people/bob/water", { ...given, startMinute: 1300 })).statusCode).toBe(400);
    expect((await req(alice.token, "PUT", "/wellness/people/carl/water", given)).statusCode).toBe(404);

    expect((await req(bob.token, "DELETE", "/wellness/water/from/alice")).statusCode).toBe(204);
    expect((await req(carl.token, "DELETE", "/wellness/people/bob/water")).statusCode).toBe(204);
    expect((await people(bob.token))[0]).toMatchObject({ givenWater: [], water: plan });
  });

  it("refuses impossible values and days far from today", async () => {
    const { token } = await login("alice");
    const bad = [
      ["PUT", "/wellness/water", { ...plan, goal: 0 }],
      ["PUT", "/wellness/water", { ...plan, startMinute: 1320, endMinute: 420 }],
      ["PUT", "/wellness/water", { ...plan, intervalMinutes: 5 }],
      ["PUT", `/wellness/water/drinks/${randomUUID()}`, { day: shift(-10) }],
      ["PUT", `/wellness/water/drinks/${randomUUID()}`, { day: "2026-02-31" }],
      ["PUT", `/wellness/medicines/${randomUUID()}`, { name: "  ", dose: "", times: [1] }],
      ["PUT", `/wellness/medicines/${randomUUID()}`, { name: "A", dose: "", times: [] }],
      ["PUT", `/wellness/medicines/${randomUUID()}`, { name: "A", dose: "", times: [1440] }],
    ] as const;
    for (const [method, url, body] of bad) expect((await req(token, method, url, body)).statusCode, `${url} ${JSON.stringify(body)}`).toBe(400);
    expect((await app.inject({ method: "GET", url: `/api/v1/wellness?day=${today}` })).statusCode).toBe(401);
  });

  it("deletes glasses and doses after 30 days, never the plan", async () => {
    const alice = await login("alice");
    const { prisma } = database;
    await req(alice.token, "PUT", "/wellness/water", plan);
    const id = randomUUID();
    await req(alice.token, "PUT", `/wellness/medicines/${id}`, { name: "A", dose: "", times: [1] });
    for (const days of [-40, -5]) {
      const day = new Date(`${shift(days)}T00:00:00.000Z`);
      await prisma.waterDrink.create({ data: { id: randomUUID(), userId: alice.id, day } });
      await prisma.medicineDose.create({ data: { medicineId: id, day, minute: 1, status: "taken" } });
    }
    expect((await new RetentionService(prisma).purge()).wellness).toBe(2);
    expect(await prisma.waterDrink.count()).toBe(1);
    expect(await prisma.medicineDose.count()).toBe(1);
    expect(await prisma.waterPlan.count()).toBe(1);
  });
});
