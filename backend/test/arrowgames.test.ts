import { describe, expect, it } from "vitest";
import { AppError } from "../src/errors.js";
import { ARROWS, ARROW_GAME, GAME, GameService, arrowDamage, type PairLookup } from "../src/games/service.js";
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
  const invite = await s.games.invite("a", CONN, "arrow");
  await s.games.accept("b", invite.id);
  s.advance(GAME.countdownMs);
  return { ...s, id: invite.id };
}

describe("Arrow Duel", () => {
  it("invites the other person and tells both phones", async () => {
    const { games, sent } = setup();
    const view = await games.invite("a", CONN, "arrow");
    expect(view).toMatchObject({ state: "invited", invitedByYou: true, yourHp: 100, peerHp: 100, yourLives: 10, peerLives: 10, yourArrows: 100, peerUsername: "bob", winner: null });
    expect(sent.at(-1)).toEqual({ to: ["a", "b"], event: { type: "game.changed", connectionId: CONN } });
    expect(games.mine("b").map((g) => g.id)).toEqual([view.id]);
    const theirs = await games.current("b", CONN);
    expect(theirs).toMatchObject({ id: view.id, invitedByYou: false, peerUsername: "alice", seed: view.seed });
  });

  it("refuses strangers and a second game while one runs", async () => {
    const { games } = setup();
    expect(await code(games.invite("c", CONN, "arrow"))).toBe("NOT_FOUND");
    const view = await games.invite("a", CONN, "arrow");
    expect(await code(games.invite("b", CONN, "arrow"))).toBe("CONFLICT");
    expect(await code(games.accept("c", view.id))).toBe("NOT_FOUND");
    // Only the invited person accepts.
    expect(await code(games.accept("a", view.id))).toBe("CONFLICT");
    expect(games.mine("c")).toEqual([]);
  });

  it("relays shots to the opponent only, after the countdown, at most about one a second", async () => {
    const { games, sent, advance } = setup();
    const { id } = await games.invite("a", CONN, "arrow");
    await games.accept("b", id);
    expect(await code(games.arrowShot("a", id, { seq: 1, vx: 10, vy: 5 }))).toBe("CONFLICT");
    advance(GAME.countdownMs);
    await games.arrowShot("a", id, { seq: 1, vx: 10, vy: 5 });
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.shot", gameId: id, seq: 1, vx: 10, vy: 5, kind: "normal" } });
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5 }))).toBe("RATE_LIMITED");
    advance(ARROW_GAME.minShotGapMs);
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5 }))).toBe("ok");
    // Sequence numbers only go up.
    advance(ARROW_GAME.minShotGapMs);
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 1, vy: 1 }))).toBe("CONFLICT");
  });

  it("counts each hit once, with the server's damage; health at zero costs a life, and the last life ends it", async () => {
    const { games, sent, advance, id } = await playing();
    let seq = 0;
    const fire = async () => {
      seq += 1;
      await games.arrowShot("a", id, { seq, vx: 10, vy: 5 });
      advance(ARROW_GAME.minShotGapMs);
      return seq;
    };
    const first = await fire();
    const after = await games.arrowHit("a", id, { seq: first, part: "head" });
    expect(after.peerHp).toBe(100 - ARROW_GAME.damage.head);
    const told = { type: "game.hit", gameId: id, seq: first, part: "head", hp: 100 - ARROW_GAME.damage.head, lives: 10, kind: "normal", weapon: "bow" };
    expect(sent.slice(-2)).toEqual([
      { to: ["b"], event: { ...told, target: "you" } },
      { to: ["a"], event: { ...told, target: "peer" } },
    ]);
    expect(await code(games.arrowHit("a", id, { seq: first, part: "head" }))).toBe("CONFLICT");
    // A hit needs a shot of one's own.
    expect(await code(games.arrowHit("b", id, { seq: first, part: "head" }))).toBe("CONFLICT");
    // Two more head shots take the first life; b stands up again with full health.
    await games.arrowHit("a", id, { seq: await fire(), part: "head" });
    let view = await games.arrowHit("a", id, { seq: await fire(), part: "head" });
    expect(view).toMatchObject({ state: "playing", peerHp: GAME.maxHp, peerLives: 9 });
    expect(sent.at(-1)?.event).toMatchObject({ type: "game.hit", hp: GAME.maxHp, lives: 9 });
    let shots = 3;
    while (view.state === "playing") {
      view = await games.arrowHit("a", id, { seq: await fire(), part: "head" });
      shots += 1;
    }
    expect(shots).toBe(3 * GAME.livesPerPlayer);
    expect(view).toMatchObject({ state: "over", winner: "you", endReason: "won", peerHp: 0, peerLives: 0 });
    expect(await games.current("b", CONN)).toMatchObject({ winner: "peer", yourHp: 0, yourLives: 0 });
  });

  it("special arrows: their own wait, their damage, splash only for bombs, and ice freezes the bow", async () => {
    const { games, advance, id } = await playing();
    await games.arrowShot("a", id, { seq: 1, vx: 10, vy: 5, kind: "axe" });
    expect((await games.arrowHit("a", id, { seq: 1, part: "body" })).peerHp).toBe(100 - arrowDamage("axe", "body"));
    advance(ARROW_GAME.minShotGapMs);
    // The axe needs its own wait; a normal arrow does not.
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5, kind: "axe" }))).toBe("RATE_LIMITED");
    // Close to the end of its wait (network delays) it is allowed.
    advance(ARROWS.axe.cooldownMs - ARROW_GAME.waitSlackMs - ARROW_GAME.minShotGapMs);
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5, kind: "axe" }))).toBe("ok");
    advance(ARROW_GAME.minShotGapMs);
    await games.arrowShot("a", id, { seq: 3, vx: 10, vy: 5 });
    expect(await code(games.arrowHit("a", id, { seq: 3, part: "splash" }))).toBe("CONFLICT");
    advance(ARROW_GAME.minShotGapMs);
    await games.arrowShot("a", id, { seq: 4, vx: 10, vy: 5, kind: "bomb" });
    expect((await games.arrowHit("a", id, { seq: 4, part: "splash" })).peerHp).toBe(100 - arrowDamage("axe", "body") - ARROW_GAME.splashDamage);
    advance(ARROW_GAME.minShotGapMs);
    await games.arrowShot("a", id, { seq: 5, vx: 10, vy: 5, kind: "ice" });
    await games.arrowHit("a", id, { seq: 5, part: "legs" });
    expect(await code(games.arrowShot("b", id, { seq: 1, vx: -10, vy: 5 }))).toBe("RATE_LIMITED");
    advance(ARROW_GAME.freezeMs - ARROW_GAME.waitSlackMs);
    expect(await code(games.arrowShot("b", id, { seq: 1, vx: -10, vy: 5 }))).toBe("ok");
    expect(arrowDamage("fire", "head")).toBe(Math.round(ARROW_GAME.damage.head * ARROWS.fire.mult));
  });

  it("gives each archer 100 arrows and, once all have landed, more lives then more health win (equal is a draw)", async () => {
    const { games, advance, id } = await playing();
    const seqs: Record<string, number> = { a: 0, b: 0 };
    const fire = async (who: "a" | "b") => {
      seqs[who] = seqs[who]! + 1;
      await games.arrowShot(who, id, { seq: seqs[who]!, vx: who === "a" ? 10 : -10, vy: 5 });
      return seqs[who]!;
    };
    for (let i = 0; i < ARROW_GAME.arrowsPerPlayer; i++) {
      const a = await fire("a");
      const b = await fire("b");
      // b loses one life early (three head shots) but stands up with full health: fewer lives still loses.
      await games.arrowHit("a", id, { seq: a, part: i < 3 ? "head" : "miss" });
      if (i < ARROW_GAME.arrowsPerPlayer - 1) await games.arrowHit("b", id, { seq: b, part: "miss" });
      advance(ARROW_GAME.minShotGapMs);
    }
    expect(await code(games.arrowShot("a", id, { seq: 99, vx: 10, vy: 5 }))).toBe("CONFLICT");
    // b's last arrow is still in the air.
    const flying = await games.current("a", CONN);
    expect(flying).toMatchObject({ state: "playing", yourArrows: 0, peerArrows: 0, peerHp: GAME.maxHp, peerLives: GAME.livesPerPlayer - 1 });
    expect((await games.arrowHit("b", id, { seq: seqs.b!, part: "miss" }))).toMatchObject({ state: "over", endReason: "arrows", winner: "peer" });

    // A phone that never reports its last arrow: the game still ends, and equal health is a draw.
    const d = await playing();
    for (let i = 1; i <= ARROW_GAME.arrowsPerPlayer; i++) {
      await d.games.arrowShot("a", d.id, { seq: i, vx: 10, vy: 5 });
      await d.games.arrowShot("b", d.id, { seq: i, vx: -10, vy: 5 });
      d.advance(ARROW_GAME.minShotGapMs);
    }
    expect(await d.games.current("a", CONN)).toMatchObject({ state: "playing" });
    d.advance(ARROW_GAME.lastArrowMs);
    expect(await d.games.current("a", CONN)).toMatchObject({ state: "over", endReason: "arrows", winner: null });
  });

  it("a won Arrow Duel draws for the buckets too", async () => {
    const p = await playing();
    const awarded: string[] = [];
    p.games.onTreat = async (_c, _w, _l, kind) => {
      awarded.push(kind);
    };
    p.games.drawTreat = () => "date";
    let view = await p.games.current("a", CONN);
    for (let seq = 1; view!.state === "playing"; seq++) {
      await p.games.arrowShot("a", p.id, { seq, vx: 10, vy: 5 });
      view = await p.games.arrowHit("a", p.id, { seq, part: "head" });
      p.advance(ARROW_GAME.minShotGapMs);
    }
    expect(view).toMatchObject({ state: "over", winner: "you", treat: "date", kind: "arrow" });
    expect(awarded).toEqual(["date"]);
  });

  it("keeps the two games apart: no gun frames in Arrow Duel, no arrows in Jet Duel", async () => {
    const p = await playing();
    expect(() => p.games.fire("a", p.id, { seq: 1, x: 10, y: 4, angle: 0, weapon: "pistol" })).toThrow();
    // Archers move since 2026-12-06, but only on Arrow Duel's smaller field.
    expect(() => p.games.move("a", p.id, { x: 60, y: 4, vx: 0, vy: 0, aim: 0, f: 0 })).toThrow();
    const s = setup();
    const jet = await s.games.invite("a", CONN, "jet");
    await s.games.accept("b", jet.id);
    s.advance(GAME.countdownMs);
    expect(jet).toMatchObject({ kind: "jet", yourArrows: 0 });
    expect(await code(s.games.arrowShot("a", jet.id, { seq: 1, vx: 10, vy: 5 }))).toBe("CONFLICT");
  });

  it("leaving hands the win to the other person; declining or withdrawing an invite has no winner", async () => {
    const left = await playing();
    expect(await left.games.leave("b", left.id)).toMatchObject({ state: "over", winner: "peer", endReason: "left" });

    const s = setup();
    const declined = await s.games.invite("a", CONN, "arrow");
    expect(await s.games.leave("b", declined.id)).toMatchObject({ state: "over", winner: null, endReason: "declined" });
    // A finished game makes room for a new invite.
    const again = await s.games.invite("b", CONN, "arrow");
    expect(await s.games.leave("b", again.id)).toMatchObject({ endReason: "cancelled" });
  });

  it("ends unanswered invites and quiet games, then forgets them", async () => {
    const s = setup();
    await s.games.invite("a", CONN, "arrow");
    s.advance(GAME.inviteTtlMs);
    expect(await s.games.current("a", CONN)).toMatchObject({ state: "over", endReason: "expired" });
    s.advance(GAME.keepOverMs);
    expect(await s.games.current("a", CONN)).toBeNull();
    expect(s.games.count()).toBe(0);

    const p = await playing();
    p.advance(GAME.idleMs);
    expect(await p.games.current("b", CONN)).toMatchObject({ state: "over", endReason: "idle", winner: null });
  });

  it("archers move (owner 2026-12-06): places are relayed, shots carry where they left the bow", async () => {
    const { games, sent, id } = await playing();
    games.move("a", id, { x: 7.5, y: 3, vx: 2, vy: 4, aim: 0, f: 1 });
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.move", gameId: id, x: 7.5, y: 3, vx: 2, vy: 4, aim: 0, f: 1 } });
    expect(() => games.move("a", id, { x: 7.5, y: 30, vx: 0, vy: 0, aim: 0, f: 0 })).toThrow();
    await games.arrowShot("a", id, { seq: 1, vx: 10, vy: 5, x: 8, y: 4.5 });
    expect(sent.at(-1)).toEqual({ to: ["b"], event: { type: "game.shot", gameId: id, seq: 1, vx: 10, vy: 5, kind: "normal", x: 8, y: 4.5 } });
    // Both or neither, and on the field.
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5, x: 8 }))).toBe("VALIDATION_FAILED");
    expect(await code(games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5, x: 80, y: 1 }))).toBe("VALIDATION_FAILED");
  });

  it("the archer an arrow flies at tells how it ended; each arrow counts once, whoever tells first", async () => {
    const { games, sent, advance, id } = await playing();
    await games.arrowShot("a", id, { seq: 1, vx: 10, vy: 5, kind: "fire" });
    advance(ARROW_GAME.minShotGapMs);
    // b was struck: b's own health drops, both phones hear it.
    const view = await games.arrowHit("b", id, { seq: 1, part: "body", by: "peer" });
    const hp = 100 - arrowDamage("fire", "body");
    expect(view).toMatchObject({ yourHp: hp, peerHp: 100 });
    expect(sent.slice(-2).map((e) => [e.to, e.event])).toEqual([
      [["b"], expect.objectContaining({ type: "game.hit", seq: 1, hp, target: "you", kind: "fire" })],
      [["a"], expect.objectContaining({ type: "game.hit", seq: 1, hp, target: "peer" })],
    ]);
    // The shooter (an app from before) telling the same arrow is too late.
    expect(await code(games.arrowHit("a", id, { seq: 1, part: "head" }))).toBe("CONFLICT");
    // Nobody can tell about an arrow of their own as "by peer".
    await games.arrowShot("b", id, { seq: 1, vx: -10, vy: 5 });
    expect(await code(games.arrowHit("b", id, { seq: 1, part: "head", by: "peer" }))).toBe("CONFLICT");
    // A dodged arrow: a miss, no damage.
    await games.arrowShot("a", id, { seq: 2, vx: 10, vy: 5 });
    const dodged = await games.arrowHit("b", id, { seq: 2, part: "miss", by: "peer" });
    expect(dodged.yourHp).toBe(hp);
  });
});
