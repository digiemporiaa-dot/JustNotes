import { describe, expect, it } from "vitest";
import { AppError } from "../src/errors.js";
import { GAME, GameService, TREAT_DRAWS, WEAPONS, type PairLookup, type Weapon } from "../src/games/service.js";
import type { EventPublisher, RealtimeEvent } from "../src/realtime/events.js";

const CONN = "11111111-1111-4111-8111-111111111111";
const users: Record<string, string> = { a: "alice", b: "bob" };

/** a and b are paired on CONN; c is a stranger. */
const pairs: PairLookup = async (connectionId, userId) => {
  if (connectionId !== CONN || !(userId in users)) return null;
  const peerId = userId === "a" ? "b" : "a";
  return { peerId, peerUsername: users[peerId]! };
};

function setup() {
  let now = 1_000_000;
  const sent: { to: readonly string[]; event: RealtimeEvent }[] = [];
  const events: EventPublisher = { publish: (to, event) => sent.push({ to, event }) };
  const games = new GameService(pairs, events, null, () => now);
  return { games, sent, advance: (ms: number) => (now += ms) };
}

async function code(p: Promise<unknown> | (() => unknown)): Promise<string> {
  try {
    await (typeof p === "function" ? p() : p);
  } catch (e) {
    if (e instanceof AppError) return e.code;
    throw e;
  }
  return "ok";
}

async function playing() {
  const s = setup();
  const invite = await s.games.invite("a", CONN, "jet");
  await s.games.accept("b", invite.id);
  s.advance(GAME.countdownMs);
  return { ...s, id: invite.id };
}

describe("Arrow Duel games", () => {
  it("invites the other person and tells both phones", async () => {
    const { games, sent } = setup();
    const view = await games.invite("a", CONN, "jet");
    expect(view).toMatchObject({ state: "invited", invitedByYou: true, yourHp: 100, peerHp: 100, yourLives: 10, peerLives: 10, peerUsername: "bob", winner: null });
    expect(sent.at(-1)).toEqual({ to: ["a", "b"], event: { type: "game.changed", connectionId: CONN } });
    expect(games.mine("b").map((g) => g.id)).toEqual([view.id]);
    const theirs = await games.current("b", CONN);
    expect(theirs).toMatchObject({ id: view.id, invitedByYou: false, peerUsername: "alice", seed: view.seed });
  });

  it("refuses strangers and a second game while one runs", async () => {
    const { games } = setup();
    expect(await code(games.invite("c", CONN))).toBe("NOT_FOUND");
    const view = await games.invite("a", CONN, "jet");
    expect(await code(games.invite("b", CONN))).toBe("CONFLICT");
    expect(await code(games.accept("c", view.id))).toBe("NOT_FOUND");
    // Only the invited person accepts.
    expect(await code(games.accept("a", view.id))).toBe("CONFLICT");
    expect(games.mine("c")).toEqual([]);
  });

  it("relays movement and shots to the opponent only, after the countdown, no faster than each gun allows", async () => {
    const { games, sent, advance } = setup();
    const { id } = await games.invite("a", CONN, "jet");
    const at = { x: 10, y: 4, angle: 0.3 };
    expect(await code(() => games.fire("a", id, { seq: 1, ...at, weapon: "pistol" }))).toBe("CONFLICT");
    await games.accept("b", id);
    expect(await code(() => games.fire("a", id, { seq: 1, ...at, weapon: "pistol" }))).toBe("CONFLICT");
    // Moving is fine during the countdown.
    games.move("a", id, { x: 10, y: 4, vx: 3, vy: -1, aim: 0.5, f: 3 });
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.move", gameId: id, x: 10, y: 4, vx: 3, vy: -1, aim: 0.5, f: 3 } });
    expect(await code(() => games.move("a", id, { x: 500, y: 4, vx: 0, vy: 0, aim: 0, f: 0 }))).toBe("VALIDATION_FAILED");
    expect(await code(() => games.move("a", id, { x: 1, y: Number.NaN, vx: 0, vy: 0, aim: 0, f: 0 }))).toBe("VALIDATION_FAILED");
    expect(await code(() => games.move("c", id, { x: 1, y: 1, vx: 0, vy: 0, aim: 0, f: 0 }))).toBe("NOT_FOUND");
    advance(GAME.countdownMs);
    games.fire("a", id, { seq: 1, ...at, weapon: "pistol" });
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.fire", gameId: id, seq: 1, x: 10, y: 4, angle: 0.3, weapon: "pistol" } });
    expect(await code(() => games.fire("a", id, { seq: 2, ...at, weapon: "pistol" }))).toBe("RATE_LIMITED");
    // Each gun has its own wait; network delays are allowed for.
    expect(await code(() => games.fire("a", id, { seq: 2, ...at, weapon: "rifle" }))).toBe("ok");
    advance(WEAPONS.pistol.gapMs * GAME.gapSlack);
    expect(await code(() => games.fire("a", id, { seq: 3, ...at, weapon: "pistol" }))).toBe("ok");
    // Sequence numbers only go up.
    advance(WEAPONS.pistol.gapMs);
    expect(await code(() => games.fire("a", id, { seq: 3, ...at, weapon: "pistol" }))).toBe("CONFLICT");
  });

  it("counts each hit once with the gun's damage; health at zero costs a life and a short wait, the last life ends it", async () => {
    const { games, sent, advance, id } = await playing();
    let seq = 0;
    const shoot = (weapon: Weapon = "pistol") => {
      seq += 1;
      games.fire("a", id, { seq, x: 10, y: 4, angle: 0, weapon });
      advance(WEAPONS[weapon].gapMs);
      return seq;
    };
    const first = shoot();
    const after = games.hit("a", id, { seq: first, part: "head" });
    const hp = 100 - WEAPONS.pistol.damage.head;
    expect(after.peerHp).toBe(hp);
    const hit = { type: "game.hit", gameId: id, seq: first, part: "head", hp, lives: 10, weapon: "pistol", kind: "normal" };
    expect(sent.slice(-2)).toEqual([
      { to: ["b"], event: { ...hit, target: "you" } },
      { to: ["a"], event: { ...hit, target: "peer" } },
    ]);
    expect(await code(() => games.hit("a", id, { seq: first, part: "head" }))).toBe("CONFLICT");
    // A hit needs a shot of one's own.
    expect(await code(() => games.hit("b", id, { seq: first, part: "head" }))).toBe("CONFLICT");
    expect(games.hit("a", id, { seq: shoot("rifle"), part: "legs" }).peerHp).toBe(hp - WEAPONS.rifle.damage.legs);
    // Pistol head shots take the first life; b comes back with full health after a short wait.
    let view = games.hit("a", id, { seq: shoot(), part: "head" });
    while (view.peerLives === 10) view = games.hit("a", id, { seq: shoot(), part: "head" });
    expect(view).toMatchObject({ state: "playing", peerHp: GAME.maxHp, peerLives: 9 });
    // While b is down, hits do not count, and b cannot shoot.
    expect(games.hit("a", id, { seq: shoot(), part: "head" }).peerHp).toBe(GAME.maxHp);
    expect(await code(() => games.fire("b", id, { seq: 1, x: 60, y: 4, angle: 3, weapon: "pistol" }))).toBe("CONFLICT");
    advance(GAME.respawnMs);
    expect(await code(() => games.fire("b", id, { seq: 1, x: 60, y: 4, angle: 3, weapon: "pistol" }))).toBe("ok");
    while (view.state === "playing") {
      view = games.hit("a", id, { seq: shoot(), part: "head" });
      if (view.peerHp === GAME.maxHp) advance(GAME.respawnMs);
    }
    expect(view).toMatchObject({ state: "over", winner: "you", endReason: "won", peerHp: 0, peerLives: 0 });
    expect(await games.current("b", CONN)).toMatchObject({ winner: "peer", yourHp: 0, yourLives: 0 });
  });

  it("ends when the time is up: more lives win, then more health; equal is a draw", async () => {
    const p = await playing();
    p.games.fire("b", p.id, { seq: 1, x: 60, y: 4, angle: 3, weapon: "rifle" });
    p.games.hit("b", p.id, { seq: 1, part: "body" });
    const view = await p.games.current("a", CONN);
    expect(Date.parse(view!.endsAt!) - Date.parse(view!.startsAt!)).toBe(GAME.roundMs);
    // Moving keeps the game from going quiet.
    for (let t = 0; t < GAME.roundMs; t += GAME.idleMs / 2) {
      p.games.move("a", p.id, { x: 10, y: 4, vx: 0, vy: 0, aim: 0, f: 0 });
      p.advance(GAME.idleMs / 2);
    }
    expect(await p.games.current("a", CONN)).toMatchObject({ state: "over", endReason: "time", winner: "peer", yourHp: 100 - WEAPONS.rifle.damage.body });

    const d = await playing();
    for (let t = 0; t < GAME.roundMs; t += GAME.idleMs / 2) {
      d.games.move("b", d.id, { x: 60, y: 4, vx: 0, vy: 0, aim: 0, f: 0 });
      d.advance(GAME.idleMs / 2);
    }
    expect(await d.games.current("a", CONN)).toMatchObject({ state: "over", endReason: "time", winner: null, treat: null });
  });

  it("a won duel draws a party, date, gift or nothing, a quarter each; nothing adds no bucket item", async () => {
    // The default draw covers all four, about evenly.
    const { games } = setup();
    const counts = new Map<string, number>();
    for (let i = 0; i < 4000; i++) {
      const d = games.drawTreat();
      counts.set(d, (counts.get(d) ?? 0) + 1);
    }
    expect([...counts.keys()].sort()).toEqual([...TREAT_DRAWS].sort());
    for (const n of counts.values()) expect(n).toBeGreaterThan(800);

    const awarded: string[] = [];
    for (const draw of ["empty", "gift"] as const) {
      const p = await playing();
      p.games.onTreat = async (_c, _w, _l, kind) => {
        awarded.push(kind);
      };
      p.games.drawTreat = () => draw;
      let view = await p.games.current("a", CONN);
      for (let seq = 1; view!.state === "playing"; seq++) {
        p.games.fire("a", p.id, { seq, x: 10, y: 4, angle: 0, weapon: "pistol" });
        view = p.games.hit("a", p.id, { seq, part: "head" });
        p.advance(GAME.respawnMs);
      }
      expect(view).toMatchObject({ state: "over", winner: "you", treat: draw });
    }
    expect(awarded).toEqual(["gift"]);
  });

  it("leaving hands the win to the other person; declining or withdrawing an invite has no winner", async () => {
    const left = await playing();
    expect(await left.games.leave("b", left.id)).toMatchObject({ state: "over", winner: "peer", endReason: "left" });

    const s = setup();
    const declined = await s.games.invite("a", CONN, "jet");
    expect(await s.games.leave("b", declined.id)).toMatchObject({ state: "over", winner: null, endReason: "declined" });
    // A finished game makes room for a new invite.
    const again = await s.games.invite("b", CONN);
    expect(await s.games.leave("b", again.id)).toMatchObject({ endReason: "cancelled" });
  });

  it("ends unanswered invites and quiet games, then forgets them", async () => {
    const s = setup();
    await s.games.invite("a", CONN, "jet");
    s.advance(GAME.inviteTtlMs);
    expect(await s.games.current("a", CONN)).toMatchObject({ state: "over", endReason: "expired" });
    s.advance(GAME.keepOverMs);
    expect(await s.games.current("a", CONN)).toBeNull();
    expect(s.games.count()).toBe(0);

    const p = await playing();
    p.advance(GAME.idleMs);
    expect(await p.games.current("b", CONN)).toMatchObject({ state: "over", endReason: "idle", winner: null });
  });
});
