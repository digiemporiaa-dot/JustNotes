import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { connectedPeople } from "../src/connections/people.js";
import { PrismaDatabase } from "../src/db/database.js";
import { resetDatabase, TEST_DB_URL, testConfig } from "./helpers.js";

/** The one rule behind who sees whose notes, reminders and finance. */
describe.skipIf(!TEST_DB_URL)("the people a user is connected with (PostgreSQL)", () => {
  let database: PrismaDatabase;
  beforeAll(() => {
    database = new PrismaDatabase(testConfig({ DATABASE_URL: TEST_DB_URL ?? "postgresql://unused/x" }), "prisma/migrations");
  });
  afterAll(() => database.close());
  beforeEach(() => resetDatabase(database.prisma));

  const user = async (slot: number, username: string) =>
    (await database.prisma.user.create({ data: { slot, username, passwordHash: "x", passwordChangedAt: new Date() } })).id;
  const connect = async (a: string, b: string) => {
    const [userAId, userBId] = [a, b].sort() as [string, string];
    return (await database.prisma.connection.create({ data: { userAId, userBId } })).id;
  };

  it("is the user alone when they are connected with nobody, whoever else exists", async () => {
    const [me] = [await user(1, "self"), await user(2, "stranger")];
    expect(await connectedPeople(database.prisma, me)).toEqual({ ids: [me], nicknames: new Map() });
  });

  it("is the user first, then only those connected with them directly, on either side of the pair", async () => {
    const [me, a, b, far] = [await user(1, "self"), await user(2, "anna"), await user(3, "bela"), await user(4, "faraway")];
    await connect(me, a);
    await connect(b, me);
    // A friend of a friend stays unseen.
    await connect(a, far);
    const { ids } = await connectedPeople(database.prisma, me);
    expect(ids[0]).toBe(me);
    expect([...ids].sort()).toEqual([me, a, b].sort());
  });

  it("gives the user's own names for the others, not what the others call them", async () => {
    const [me, a, b] = [await user(1, "self"), await user(2, "anna"), await user(3, "bela")];
    const [withA, withB] = [await connect(me, a), await connect(me, b)];
    await database.prisma.nickname.createMany({
      data: [
        { connectionId: withA, userId: me, nickname: "Bhai" },
        { connectionId: withB, userId: b, nickname: "Their name for me" },
      ],
    });
    expect((await connectedPeople(database.prisma, me)).nicknames).toEqual(new Map([[a, "Bhai"]]));
  });
});
