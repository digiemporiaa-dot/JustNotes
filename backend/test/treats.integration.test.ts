import { randomInt } from "node:crypto";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildApp } from "../src/app.js";
import { PasswordHasher } from "../src/auth/passwords.js";
import { AuthService } from "../src/auth/service.js";
import { PrismaDatabase } from "../src/db/database.js";
import { ConnectionService } from "../src/connections/service.js";
import { GAME, GameService, prismaPairs } from "../src/games/service.js";
import { TREAT_KINDS, TreatService } from "../src/treats/service.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

/** A tiny but real JPEG header; the server only checks the start of the file and the size. */
const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.alloc(64, 7)]);

describe.skipIf(!TEST_DB_URL)("Party/Date/Gift buckets (PostgreSQL)", () => {
  const config = testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" });
  let database: PrismaDatabase;
  let auth: AuthService;
  let app: FastifyInstance;
  let treats: TreatService;
  let games: GameService;
  let ip = 0;
  /** The games' clock runs ahead of the real one by this much, so a duel can be played without waiting. */
  let ahead = 0;

  beforeAll(() => {
    database = new PrismaDatabase(config, "prisma/migrations");
    auth = new AuthService(database.prisma, new PasswordHasher({ memoryCost: 1024, timeCost: 1 }));
  });
  afterAll(async () => {
    await database.close();
  });
  beforeEach(async () => {
    await resetDatabase(database.prisma);
    treats = new TreatService(database.prisma);
    const connections = new ConnectionService(database.prisma);
    connections.treats = treats;
    ahead = 0;
    games = new GameService(prismaPairs(database.prisma), null, null, () => Date.now() + ahead);
    games.onTreat = (c, w, l, kind) => treats.award(c, w, l, kind);
    // Never the empty draw here: these tests need an item in the bucket.
    games.drawTreat = () => TREAT_KINDS[randomInt(TREAT_KINDS.length)]!;
    app = buildApp({
      config,
      database: { checkReadiness: database.checkReadiness.bind(database), close: async () => {} },
      auth,
      connections,
      games,
      treats,
      logger: false,
    });
    await app.ready();
  });
  afterEach(async () => {
    await app.close();
  });

  async function login(username: string) {
    const { temporaryPassword } = await auth.createUser(username, { type: "system", id: null });
    const remoteAddress = `203.0.113.${++ip % 250}`;
    const first = (await app.inject({ method: "POST", url: "/api/v1/auth/login", payload: { username, password: temporaryPassword }, remoteAddress })).json();
    const changed = await app.inject({
      method: "POST",
      url: "/api/v1/auth/change-password",
      headers: { authorization: `Bearer ${first.accessToken}` },
      payload: { currentPassword: temporaryPassword, newPassword: "a long passphrase 123" },
      remoteAddress,
    });
    return changed.json().accessToken as string;
  }
  const req = (token: string, method: "GET" | "POST", url: string, payload?: object) =>
    app.inject({ method, url: `/api/v1${url}`, headers: { authorization: `Bearer ${token}` }, ...(payload ? { payload } : {}) });
  const id = async (username: string) => (await database.prisma.user.findUnique({ where: { username } }))!.id;

  async function connectUsers(a: string, b: string) {
    const [userAId, userBId] = [await id(a), await id(b)].sort();
    const c = await database.prisma.connection.create({ data: { userAId: userAId!, userBId: userBId! } });
    await database.prisma.conversation.create({ data: { connectionId: c.id, participants: { create: [{ userId: userAId! }, { userId: userBId! }] } } });
    return c.id;
  }

  it("a won duel puts a random party, date or gift in the bucket, owed by the loser", async () => {
    const alice = await login("alice");
    const bob = await login("bob");
    const conn = await connectUsers("alice", "bob");
    const [a, b] = [await id("alice"), await id("bob")];
    const game = await games.invite(a, conn);
    await games.accept(b, game.id);
    // Straight to a win: head shots after the countdown until every life is gone.
    ahead += GAME.countdownMs + 20;
    let view = game;
    for (let seq = 1; view.state !== "over"; seq++) {
      games.fire(a, game.id, { seq, x: 10, y: 4, angle: 0, weapon: "pistol" });
      view = games.hit(a, game.id, { seq, part: "head" });
      ahead += GAME.respawnMs + 10;
    }
    expect(view.treat).toMatch(/^(party|date|gift)$/);
    // The bucket is written right after the game ends.
    await new Promise((r) => setTimeout(r, 100));
    const list = (await req(bob, "GET", `/connections/${conn}/treats`)).json();
    expect(list.items).toHaveLength(1);
    expect(list.items[0]).toMatchObject({ kind: view.treat, owedByYou: true, status: "owed", hasPhoto: false });
    expect(list.counts[view.treat!]).toEqual({ done: 0, total: 1 });
    const row = (await req(alice, "GET", "/connections")).json().items[0];
    expect(row.treats[view.treat!]).toEqual({ done: 0, total: 1 });
  }, 20_000);

  it("the loser sends a photo, the winner rejects (deleted, owed again) or approves (done, kept)", async () => {
    const alice = await login("alice");
    const bob = await login("bob");
    const carol = await login("carol");
    const conn = await connectUsers("alice", "bob");
    await treats.award(conn, await id("alice"), await id("bob"), "gift");
    const item = (await req(bob, "GET", `/connections/${conn}/treats`)).json().items[0];
    const photo = (token: string, body: Buffer, type = "image/jpeg") =>
      app.inject({ method: "POST", url: `/api/v1/treats/${item.id}/photo`, headers: { authorization: `Bearer ${token}`, "content-type": type }, payload: body });

    // Only the loser sends it, only a JPEG; strangers see nothing.
    expect((await photo(alice, JPEG)).statusCode).toBe(409);
    expect((await photo(bob, Buffer.from("not a jpeg at all"))).statusCode).toBe(415);
    expect((await photo(carol, JPEG)).statusCode).toBe(404);
    expect((await req(carol, "GET", `/connections/${conn}/treats`)).statusCode).toBe(404);
    expect((await photo(bob, Buffer.alloc(3 * 1024 * 1024, 0xff))).statusCode).toBe(413);

    const sent = await photo(bob, JPEG);
    expect(sent.statusCode).toBe(200);
    expect(sent.json()).toMatchObject({ status: "submitted", hasPhoto: true });
    const got = await req(alice, "GET", `/treats/${item.id}/photo`);
    expect(got.headers["content-type"]).toBe("image/jpeg");
    expect(got.rawPayload.equals(JPEG)).toBe(true);
    // Only the winner decides.
    expect((await req(bob, "POST", `/treats/${item.id}/approve`, {})).statusCode).toBe(409);

    expect((await req(alice, "POST", `/treats/${item.id}/reject`, {})).json()).toMatchObject({ status: "owed", hasPhoto: false });
    expect((await req(alice, "GET", `/treats/${item.id}/photo`)).statusCode).toBe(404);

    await photo(bob, JPEG);
    expect((await req(alice, "POST", `/treats/${item.id}/approve`, {})).json()).toMatchObject({ status: "done", hasPhoto: true });
    expect((await req(bob, "GET", `/treats/${item.id}/photo`)).statusCode).toBe(200);
    expect((await req(alice, "GET", `/connections/${conn}/treats`)).json().counts.gift).toEqual({ done: 1, total: 1 });
    expect((await photo(bob, JPEG)).statusCode).toBe(409);
  });
});
