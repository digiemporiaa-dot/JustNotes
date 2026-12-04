import { describe, expect, it } from "vitest";
import { AppError } from "../src/errors.js";
import { ARROWS, GAME, GameService, TREAT_DRAWS, damageOf, type PairLookup } from "../src/games/service.js";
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

async function code(p: Promise<unknown>): Promise<string> {
  try {
    await p;
  } catch (e) {
    if (e instanceof AppError) return e.code;
    throw e;
  }
  return "ok";
}

async function playing() {
  const s = setup();
  const invite = await s.games.invite("a", CONN);
  await s.games.accept("b", invite.id);
  s.advance(GAME.countdownMs);
  return { ...s, id: invite.id };
}

describe("Arrow Duel games", () => {
  it("invites the other person and tells both phones", async () => {
    const { games, sent } = setup();
    const view = await games.invite("a", CONN);
    expect(view).toMatchObject({ state: "invited", invitedByYou: true, yourHp: 100, peerHp: 100, yourLives: 10, peerLives: 10, yourArrows: 100, peerUsername: "bob", winner: null });
    expect(sent.at(-1)).toEqual({ to: ["a", "b"], event: { type: "game.changed", connectionId: CONN } });
    expect(games.mine("b").map((g) => g.id)).toEqual([view.id]);
    const theirs = await games.current("b", CONN);
    expect(theirs).toMatchObject({ id: view.id, invitedByYou: false, peerUsername: "alice", seed: view.seed });
  });

  it("refuses strangers and a second game while one runs", async () => {
    const { games } = setup();
    expect(await code(games.invite("c", CONN))).toBe("NOT_FOUND");
    const view = await games.invite("a", CONN);
    expect(await code(games.invite("b", CONN))).toBe("CONFLICT");
    expect(await code(games.accept("c", view.id))).toBe("NOT_FOUND");
    // Only the invited person accepts.
    expect(await code(games.accept("a", view.id))).toBe("CONFLICT");
    expect(games.mine("c")).toEqual([]);
  });

  it("relays shots to the opponent only, after the countdown, at most about one a second", async () => {
    const { games, sent, advance } = setup();
    const { id } = await games.invite("a", CONN);
    await games.accept("b", id);
    expect(await code(games.shot("a", id, { seq: 1, vx: 10, vy: 5 }))).toBe("CONFLICT");
    advance(GAME.countdownMs);
    await games.shot("a", id, { seq: 1, vx: 10, vy: 5 });
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.shot", gameId: id, seq: 1, vx: 10, vy: 5, kind: "normal" } });
    expect(await code(games.shot("a", id, { seq: 2, vx: 10, vy: 5 }))).toBe("RATE_LIMITED");
    advance(GAME.minShotGapMs);
    expect(await code(games.shot("a", id, { seq: 2, vx: 10, vy: 5 }))).toBe("ok");
    // Sequence numbers only go up.
    advance(GAME.minShotGapMs);
    expect(await code(games.shot("a", id, { seq: 2, vx: 1, vy: 1 }))).toBe("CONFLICT");
  });

  it("counts each hit once, with the server's damage; health at zero costs a life, and the last life ends it", async () => {
    const { games, sent, advance, id } = await playing();
    let seq = 0;
    const fire = async () => {
      seq += 1;
      await games.shot("a", id, { seq, vx: 10, vy: 5 });
      advance(GAME.minShotGapMs);
      return seq;
    };
    const first = await fire();
    const after = await games.hit("a", id, { seq: first, part: "head" });
    expect(after.peerHp).toBe(100 - GAME.damage.head);
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.hit", gameId: id, seq: first, part: "head", hp: 100 - GAME.damage.head, lives: 10, kind: "normal" } });
    expect(await code(games.hit("a", id, { seq: first, part: "head" }))).toBe("CONFLICT");
    // A hit needs a shot of one's own.
    expect(await code(games.hit("b", id, { seq: first, part: "head" }))).toBe("CONFLICT");
    // Two more head shots take the first life; b stands up again with full health.
    await games.hit("a", id, { seq: await fire(), part: "head" });
    let view = await games.hit("a", id, { seq: await fire(), part: "head" });
    expect(view).toMatchObject({ state: "playing", peerHp: GAME.maxHp, peerLives: 9 });
    expect(sent.at(-1)?.event).toMatchObject({ type: "game.hit", hp: GAME.maxHp, lives: 9 });
    let shots = 3;
    while (view.state === "playing") {
      view = await games.hit("a", id, { seq: await fire(), part: "head" });
      shots += 1;
    }
    expect(shots).toBe(3 * GAME.livesPerPlayer);
    expect(view).toMatchObject({ state: "over", winner: "you", endReason: "won", peerHp: 0, peerLives: 0 });
    expect(await games.current("b", CONN)).toMatchObject({ winner: "peer", yourHp: 0, yourLives: 0 });
  });

  it("special arrows: their own wait, their damage, splash only for bombs, and ice freezes the bow", async () => {
    const { games, advance, id } = await playing();
    await games.shot("a", id, { seq: 1, vx: 10, vy: 5, kind: "axe" });
    expect((await games.hit("a", id, { seq: 1, part: "body" })).peerHp).toBe(100 - damageOf("axe", "body"));
    advance(GAME.minShotGapMs);
    // The axe needs its own wait; a normal arrow does not.
    expect(await code(games.shot("a", id, { seq: 2, vx: 10, vy: 5, kind: "axe" }))).toBe("RATE_LIMITED");
    // Close to the end of its wait (network delays) it is allowed.
    advance(ARROWS.axe.cooldownMs - GAME.waitSlackMs - GAME.minShotGapMs);
    expect(await code(games.shot("a", id, { seq: 2, vx: 10, vy: 5, kind: "axe" }))).toBe("ok");
    advance(GAME.minShotGapMs);
    await games.shot("a", id, { seq: 3, vx: 10, vy: 5 });
    expect(await code(games.hit("a", id, { seq: 3, part: "splash" }))).toBe("CONFLICT");
    advance(GAME.minShotGapMs);
    await games.shot("a", id, { seq: 4, vx: 10, vy: 5, kind: "bomb" });
    expect((await games.hit("a", id, { seq: 4, part: "splash" })).peerHp).toBe(100 - damageOf("axe", "body") - GAME.splashDamage);
    advance(GAME.minShotGapMs);
    await games.shot("a", id, { seq: 5, vx: 10, vy: 5, kind: "ice" });
    await games.hit("a", id, { seq: 5, part: "legs" });
    expect(await code(games.shot("b", id, { seq: 1, vx: -10, vy: 5 }))).toBe("RATE_LIMITED");
    advance(GAME.freezeMs - GAME.waitSlackMs);
    expect(await code(games.shot("b", id, { seq: 1, vx: -10, vy: 5 }))).toBe("ok");
    expect(damageOf("fire", "head")).toBe(Math.round(GAME.damage.head * ARROWS.fire.mult));
  });

  it("gives each archer 100 arrows and, once all have landed, more lives then more health win (equal is a draw)", async () => {
    const { games, advance, id } = await playing();
    const seqs: Record<string, number> = { a: 0, b: 0 };
    const fire = async (who: "a" | "b") => {
      seqs[who] = seqs[who]! + 1;
      await games.shot(who, id, { seq: seqs[who]!, vx: who === "a" ? 10 : -10, vy: 5 });
      return seqs[who]!;
    };
    for (let i = 0; i < GAME.arrowsPerPlayer; i++) {
      const a = await fire("a");
      const b = await fire("b");
      // b loses one life early (three head shots) but stands up with full health: fewer lives still loses.
      await games.hit("a", id, { seq: a, part: i < 3 ? "head" : "miss" });
      if (i < GAME.arrowsPerPlayer - 1) await games.hit("b", id, { seq: b, part: "miss" });
      advance(GAME.minShotGapMs);
    }
    expect(await code(games.shot("a", id, { seq: 99, vx: 10, vy: 5 }))).toBe("CONFLICT");
    // b's last arrow is still in the air.
    const flying = await games.current("a", CONN);
    expect(flying).toMatchObject({ state: "playing", yourArrows: 0, peerArrows: 0, peerHp: GAME.maxHp, peerLives: GAME.livesPerPlayer - 1 });
    expect((await games.hit("b", id, { seq: seqs.b!, part: "miss" }))).toMatchObject({ state: "over", endReason: "arrows", winner: "peer" });

    // A phone that never reports its last arrow: the game still ends, and equal health is a draw.
    const d = await playing();
    for (let i = 1; i <= GAME.arrowsPerPlayer; i++) {
      await d.games.shot("a", d.id, { seq: i, vx: 10, vy: 5 });
      await d.games.shot("b", d.id, { seq: i, vx: -10, vy: 5 });
      d.advance(GAME.minShotGapMs);
    }
    expect(await d.games.current("a", CONN)).toMatchObject({ state: "playing" });
    d.advance(GAME.lastArrowMs);
    expect(await d.games.current("a", CONN)).toMatchObject({ state: "over", endReason: "arrows", winner: null });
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
        await p.games.shot("a", p.id, { seq, vx: 10, vy: 5 });
        view = await p.games.hit("a", p.id, { seq, part: "head" });
        p.advance(GAME.minShotGapMs);
      }
      expect(view).toMatchObject({ state: "over", winner: "you", treat: draw });
    }
    expect(awarded).toEqual(["gift"]);
  });

  it("leaving hands the win to the other person; declining or withdrawing an invite has no winner", async () => {
    const left = await playing();
    expect(await left.games.leave("b", left.id)).toMatchObject({ state: "over", winner: "peer", endReason: "left" });

    const s = setup();
    const declined = await s.games.invite("a", CONN);
    expect(await s.games.leave("b", declined.id)).toMatchObject({ state: "over", winner: null, endReason: "declined" });
    // A finished game makes room for a new invite.
    const again = await s.games.invite("b", CONN);
    expect(await s.games.leave("b", again.id)).toMatchObject({ endReason: "cancelled" });
  });

  it("ends unanswered invites and quiet games, then forgets them", async () => {
    const s = setup();
    await s.games.invite("a", CONN);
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
