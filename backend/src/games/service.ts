import { randomInt, randomUUID } from "node:crypto";
import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { EventPublisher } from "../realtime/events.js";
import type { PushService } from "../push/service.js";
import { TREAT_KINDS, type TreatKind } from "../treats/service.js";

/**
 * Two live games between two paired people (D-33), each picked when inviting (owner 2026-12-06: "dono alag game
 * rahenge"):
 *
 * - **Arrow Duel** (owner 2026-12-04): archery. Each shot goes to the other phone over HTTP + a signal; each archer has
 *   10 lives and 100 arrows; when every arrow has landed, more lives win, then more health. Since 2026-12-06 (owner)
 *   the archers can walk a little and rise on a jetpack to dodge: their place goes to the other phone as WebSocket
 *   frames, and the phone of the archer an arrow flies at says whether it struck (it knows where it really stood).
 * - **Jet Duel** (owner 2026-12-05): a jetpack shooter with a pistol and a rifle on a big map. Movement, shots and hits
 *   travel as WebSocket frames (docs/14 §10); a player who loses a life is down for a moment; after 6 minutes more
 *   lives win, then more health.
 *
 * The server only referees and relays: it keeps each game in memory (nothing in the database, nothing in backups) and
 * owns the health, the lives and the winner. Each player has 10 lives of 100 health. A game also ends when someone has
 * lost every life, when someone leaves, or when it goes quiet; a server restart ends every game.
 */
export const GAME = {
  /** An invite nobody answered ends after this. */
  inviteTtlMs: 60_000,
  /** A game with no movement, shot or hit for this long ends. */
  idleMs: 120_000,
  /** Finished games are kept this long so both phones can read the result. */
  keepOverMs: 5 * 60_000,
  /** Countdown between accepting and the start. */
  countdownMs: 3_000,
  /** How long a Jet Duel lasts after the countdown. */
  roundMs: 6 * 60_000,
  /** Health of one life. */
  maxHp: 100,
  /** Lives each player has in one game (owner 2026-12-04). */
  livesPerPlayer: 10,
  /** Jet Duel: after losing a life a player is down this long; hits on them are not counted meanwhile. */
  respawnMs: 2_500,
  /** Jet Duel: shots remembered per player for hit claims. */
  openShots: 64,
  /** Shots reach the server with uneven network delays: a weapon's gap is checked at this share of it. */
  gapSlack: 0.5,
  /** Allowance for the phones' clocks and network delay around the start and a comeback. */
  clockSlackMs: 800,
  /** The map in metres (the app's domain/game/Map.kt); positions outside it (with a margin) are refused. */
  mapWidth: 72,
  mapHeight: 32,
} as const;

/** Arrow Duel's own rules (owner 2026-12-04). */
export const ARROW_GAME = {
  /**
   * The bow needs this long between two shots. The app waits 1.1 s, but shots reach the server with uneven network
   * delays, so the server allows less; a shot refused here never reaches the other phone.
   */
  minShotGapMs: 600,
  /** The same slack for a special arrow's own wait and for the ice freeze. */
  waitSlackMs: 1_500,
  damage: { head: 34, body: 20, legs: 12 } as const,
  /** Arrow launch speed limit, world units per second (the app's own limit is lower). */
  maxSpeed: 60,
  /** Arrows each archer has in one game (owner 2026-12-04; was 15). */
  arrowsPerPlayer: 100,
  /** After the last arrow of both archers, the game ends at the latest this long later (an arrow flies at most 8 s). */
  lastArrowMs: 9_000,
  /** Shots remembered per player for hit claims. */
  openShots: 16,
  /** The field in metres (the app's domain/game/arrow/ArrowPhysics.kt Field.WIDTH); places outside it are refused. */
  fieldWidth: 40,
  fieldHeight: 16,
  /** Damage of a bomb arrow that lands near the archer without striking them. */
  splashDamage: 16,
  /** An ice arrow's hit freezes the struck archer's bow this long. */
  freezeMs: 2_000,
} as const;

/**
 * Arrow kinds (owner 2026-12-04, from a reference picture of arrows): damage multiplier and the wait before the same
 * special arrow can be used again. The flight differences live in the app (they never change the damage here).
 */
export const ARROWS = {
  normal: { mult: 1, cooldownMs: 0 },
  fire: { mult: 1.3, cooldownMs: 6_000 },
  ice: { mult: 1, cooldownMs: 8_000 },
  lightning: { mult: 0.9, cooldownMs: 6_000 },
  axe: { mult: 1.6, cooldownMs: 9_000 },
  bomb: { mult: 1.2, cooldownMs: 10_000 },
} as const;

export type ArrowKind = keyof typeof ARROWS;
/** Where an arrow ended: a body part, "splash" (a bomb nearby) or "miss" (no damage; lets the game end on time). */
export type ArrowPart = keyof typeof ARROW_GAME.damage | "splash" | "miss";

/** The games (owner 2026-12-06: both kept, separate). */
export const GAME_KINDS = ["arrow", "jet"] as const;
export type GameKind = (typeof GAME_KINDS)[number];

/** The two guns (owner 2026-12-05: pistol and rifle): the time between shots and the damage per body part. */
export const WEAPONS = {
  pistol: { gapMs: 300, damage: { head: 30, body: 18, legs: 12 } },
  rifle: { gapMs: 110, damage: { head: 14, body: 9, legs: 6 } },
} as const;

export type Weapon = keyof typeof WEAPONS;
export type HitPart = "head" | "body" | "legs";
export type GameState = "invited" | "playing" | "over";
/** "arrows": Arrow Duel ended when every arrow had landed; "time": Jet Duel's time was up. */
export type GameEndReason = "won" | "arrows" | "time" | "left" | "declined" | "cancelled" | "expired" | "idle";

/** What a won duel draws for the buckets (owner 2026-12-04): a party, a date, a gift or nothing, 25 % each. */
export const TREAT_DRAWS = [...TREAT_KINDS, "empty"] as const;
export type TreatDraw = (typeof TREAT_DRAWS)[number];

/** The two people on a connection, as seen by one of them. */
export interface Pair {
  peerId: string;
  peerUsername: string;
}

export type PairLookup = (connectionId: string, userId: string) => Promise<Pair | null>;

/** A player's movement as their phone reports it (relayed to the other phone). */
export interface Move {
  x: number;
  y: number;
  vx: number;
  vy: number;
  /** Aim angle in radians. */
  aim: number;
  /** Bit flags from the app (flying, weapon, reloading …); passed on unchanged. */
  f: number;
}

export interface Fire {
  seq: number;
  x: number;
  y: number;
  angle: number;
  weapon: Weapon;
}

interface Player {
  hp: number;
  /** Lives left, counting the one being played. */
  lives: number;
  lastSeq: number;
  // Jet Duel.
  /** Down after losing a life until then. */
  downUntil: number;
  lastShotAt: Record<Weapon, number>;
  /** Shots that may still claim a hit, with their weapon. */
  open: { seq: number; weapon: Weapon }[];
  // Arrow Duel.
  /** Arrows not yet shot. */
  arrows: number;
  lastArrowAt: number;
  /** Arrows that may still claim a hit, with their kind. */
  openArrows: { seq: number; kind: ArrowKind }[];
  /** When each special arrow was last used. */
  usedAt: Partial<Record<ArrowKind, number>>;
  /** An ice hit froze this archer's bow until then. */
  frozenUntil: number;
}

interface Game {
  id: string;
  connectionId: string;
  inviterId: string;
  inviteeId: string;
  usernames: Record<string, string>;
  kind: GameKind;
  state: GameState;
  /** Layout of the field or map; the same on both phones. */
  seed: number;
  players: Record<string, Player>;
  winnerId: string | null;
  endReason: GameEndReason | null;
  createdAt: number;
  startsAt: number | null;
  /** Jet Duel: when the time is up. */
  endsAt: number | null;
  /** Arrow Duel: both archers are out of arrows; the game ends by lives and health at this time at the latest. */
  finishAt: number | null;
  lastActivity: number;
  endedAt: number | null;
  /** What the loser owes the winner (D-34), drawn when the game was won. */
  treat: TreatDraw | null;
}

export interface GameView {
  id: string;
  connectionId: string;
  /** Which game: "arrow" (Arrow Duel) or "jet" (Jet Duel). */
  kind: GameKind;
  state: GameState;
  /** True for the person who sent the invite; they start on the left of the map. */
  invitedByYou: boolean;
  seed: number;
  yourHp: number;
  peerHp: number;
  yourLives: number;
  peerLives: number;
  /** Arrow Duel: arrows each still has to shoot (Jet Duel: 0). */
  yourArrows: number;
  peerArrows: number;
  peerUsername: string;
  /** Who won: "you" or "peer"; null while it runs, and when it ended without a winner (a draw, declined, expired, idle). */
  winner: "you" | "peer" | null;
  endReason: GameEndReason | null;
  /** Party, date, gift or empty: the draw for a won game (D-34). */
  treat: TreatDraw | null;
  /** When play may begin (after the countdown); null before acceptance. */
  startsAt: string | null;
  /** Jet Duel: when the time is up; null before acceptance and in Arrow Duel. */
  endsAt: string | null;
}

export class GameService {
  private readonly byConnection = new Map<string, Game>();
  private readonly byId = new Map<string, Game>();
  private sweeper: NodeJS.Timeout | null = null;
  /** Keeps what a won game's loser owes (D-34); set by the server. */
  onTreat: ((connectionId: string, winnerId: string, loserId: string, kind: TreatKind) => Promise<void>) | null = null;
  /** The draw for a won duel; replaceable in tests. */
  drawTreat: () => TreatDraw = () => TREAT_DRAWS[randomInt(TREAT_DRAWS.length)]!;

  constructor(
    private readonly pair: PairLookup,
    private readonly events: EventPublisher | null = null,
    private readonly push: PushService | null = null,
    private readonly now: () => number = () => Date.now(),
  ) {}

  /** Starts a periodic clean-up of finished and stale games (the server only; tests sweep by calling in). */
  startSweeping(everyMs = 30_000) {
    this.sweeper ??= setInterval(() => this.sweep(), everyMs);
    this.sweeper.unref();
  }

  stop() {
    if (this.sweeper) clearInterval(this.sweeper);
    this.sweeper = null;
  }

  /** Games in memory (Admin Console health, tests). */
  count(): number {
    this.sweep();
    return this.byId.size;
  }

  async current(userId: string, connectionId: string): Promise<GameView | null> {
    await this.requirePair(connectionId, userId);
    this.sweep();
    const game = this.byConnection.get(connectionId);
    return game ? this.view(game, userId) : null;
  }

  /** The user's games that are offered or running, on any connection (the app checks this when it opens). */
  mine(userId: string): GameView[] {
    this.sweep();
    return [...this.byId.values()]
      .filter((g) => g.state !== "over" && (g.inviterId === userId || g.inviteeId === userId))
      .map((g) => this.view(g, userId));
  }

  /** Invites the other person; an earlier finished game on this connection is replaced. */
  async invite(userId: string, connectionId: string, kind: GameKind = "jet"): Promise<GameView> {
    const pair = await this.requirePair(connectionId, userId);
    this.sweep();
    const existing = this.byConnection.get(connectionId);
    if (existing && existing.state !== "over") throw appError(409, "CONFLICT");
    if (existing) this.forget(existing);
    const now = this.now();
    // The inviter's name as the other person sees it.
    const me = (await this.pair(connectionId, pair.peerId))?.peerUsername ?? "";
    const game: Game = {
      id: randomUUID(),
      connectionId,
      inviterId: userId,
      inviteeId: pair.peerId,
      kind,
      usernames: { [pair.peerId]: pair.peerUsername, [userId]: me },
      state: "invited",
      seed: randomInt(1, 2 ** 31 - 1),
      players: { [userId]: newPlayer(kind), [pair.peerId]: newPlayer(kind) },
      winnerId: null,
      endReason: null,
      createdAt: now,
      startsAt: null,
      lastActivity: now,
      endedAt: null,
      endsAt: null,
      finishAt: null,
      treat: null,
    };
    this.byConnection.set(connectionId, game);
    this.byId.set(game.id, game);
    this.changed(game);
    // Wakes the other phone if the app is not open (content-free, like every push: docs/10).
    void this.push?.notifyUser(pair.peerId, { t: "game", id: connectionId }, { highPriority: true, ttlSeconds: 60 }).catch(() => undefined);
    return this.view(game, userId);
  }

  async accept(userId: string, gameId: string): Promise<GameView> {
    const game = this.find(userId, gameId);
    if (game.state !== "invited" || game.inviteeId !== userId) throw appError(409, "CONFLICT");
    const now = this.now();
    game.state = "playing";
    game.startsAt = now + GAME.countdownMs;
    game.lastActivity = now;
    if (game.kind === "jet") {
      game.endsAt = game.startsAt + GAME.roundMs;
      // On the server, end it on time even when nobody calls in (tests sweep by calling in).
      if (this.sweeper) setTimeout(() => this.sweep(), game.endsAt - now + 50).unref();
    }
    this.changed(game);
    return this.view(game, userId);
  }

  /** Declines an invite, withdraws one's own, or leaves a game (the other person wins). */
  async leave(userId: string, gameId: string): Promise<GameView> {
    const game = this.find(userId, gameId);
    if (game.state === "over") return this.view(game, userId);
    const other = this.other(game, userId);
    if (game.state === "invited") {
      this.end(game, null, userId === game.inviterId ? "cancelled" : "declined");
    } else {
      this.end(game, other, "left");
    }
    return this.view(game, userId);
  }

  /**
   * Where a player is, how fast they move and where they aim: passed to the other phone at once. Both games: a Jet Duel
   * soldier, or an Arrow Duel archer walking and rising on its jetpack (owner 2026-12-06).
   */
  move(userId: string, gameId: string, move: Move): void {
    const game = this.find(userId, gameId);
    if (game.state !== "playing" || game.startsAt === null) throw appError(409, "CONFLICT");
    const inside = game.kind === "jet" ? onMap(move.x, move.y) : onField(move.x, move.y);
    if (!inside || !finite(move.vx, move.vy, move.aim) || Math.hypot(move.vx, move.vy) > 60) {
      throw appError(400, "VALIDATION_FAILED");
    }
    game.lastActivity = this.now();
    this.events?.publish([this.other(game, userId)], {
      type: "game.move",
      gameId: game.id,
      x: move.x,
      y: move.y,
      vx: move.vx,
      vy: move.vy,
      aim: move.aim,
      f: move.f | 0,
    });
  }

  /** A shot left this player's gun: passed to the other phone at once, and remembered for one hit claim. */
  fire(userId: string, gameId: string, shot: Fire): void {
    const game = this.running(userId, gameId, "jet");
    const now = this.now();
    if (now < game.startsAt! - GAME.clockSlackMs) throw appError(409, "CONFLICT");
    if (!onMap(shot.x, shot.y) || !finite(shot.angle)) throw appError(400, "VALIDATION_FAILED");
    const me = game.players[userId]!;
    if (shot.seq <= me.lastSeq) throw appError(409, "CONFLICT");
    if (now < me.downUntil - GAME.clockSlackMs) throw appError(409, "CONFLICT");
    if (now - me.lastShotAt[shot.weapon] < WEAPONS[shot.weapon].gapMs * GAME.gapSlack) throw appError(429, "RATE_LIMITED");
    me.lastSeq = shot.seq;
    me.lastShotAt[shot.weapon] = now;
    me.open.push({ seq: shot.seq, weapon: shot.weapon });
    if (me.open.length > GAME.openShots) me.open.shift();
    game.lastActivity = now;
    this.events?.publish([this.other(game, userId)], {
      type: "game.fire",
      gameId: game.id,
      seq: shot.seq,
      x: shot.x,
      y: shot.y,
      angle: shot.angle,
      weapon: shot.weapon,
    });
  }

  /**
   * The shooter's phone says its bullet [seq] hit the other person in [part]. Each shot counts once; the damage, the
   * health and the lives are the server's. Hits on a player who is down (just lost a life) do not count.
   */
  hit(userId: string, gameId: string, claim: { seq: number; part: HitPart }): GameView {
    const game = this.find(userId, gameId);
    if (game.kind !== "jet") throw appError(409, "CONFLICT");
    if (game.state !== "playing") return this.view(game, userId);
    const me = game.players[userId]!;
    const index = me.open.findIndex((s) => s.seq === claim.seq);
    if (index < 0) throw appError(409, "CONFLICT");
    const { weapon } = me.open[index]!;
    me.open.splice(index, 1);
    const targetId = this.other(game, userId);
    const target = game.players[targetId]!;
    const now = this.now();
    if (now < target.downUntil) return this.view(game, userId);
    target.hp = Math.max(0, target.hp - WEAPONS[weapon].damage[claim.part]);
    // Health at 0 costs a life; the player comes back with full health after a short wait while lives are left.
    if (target.hp === 0) {
      target.lives -= 1;
      if (target.lives > 0) {
        target.hp = GAME.maxHp;
        target.downUntil = now + GAME.respawnMs;
      }
    }
    game.lastActivity = now;
    const hit = { type: "game.hit" as const, gameId: game.id, seq: claim.seq, part: claim.part, hp: target.hp, lives: target.lives, weapon, kind: "normal" };
    this.events?.publish([targetId], { ...hit, target: "you" });
    this.events?.publish([userId], { ...hit, target: "peer" });
    if (target.lives === 0) this.end(game, userId, "won");
    return this.view(game, userId);
  }

  /** Arrow Duel: an arrow left this phone's bow; passed to the other phone at once. */
  async arrowShot(
    userId: string,
    gameId: string,
    shot: { seq: number; vx: number; vy: number; kind?: ArrowKind; x?: number; y?: number },
  ): Promise<void> {
    const kind = shot.kind ?? "normal";
    // Where the arrow left the bow (the archer may have moved, owner 2026-12-06); an app from before sends none.
    const from = shot.x !== undefined && shot.y !== undefined ? { x: shot.x, y: shot.y } : null;
    if ((shot.x === undefined) !== (shot.y === undefined) || (from && !onField(from.x, from.y))) {
      throw appError(400, "VALIDATION_FAILED", [{ path: "/x", rule: "range" }]);
    }
    const game = this.find(userId, gameId);
    const now = this.now();
    if (game.kind !== "arrow" || game.state !== "playing" || game.startsAt === null || now < game.startsAt) throw appError(409, "CONFLICT");
    const me = game.players[userId]!;
    if (shot.seq <= me.lastSeq || me.arrows === 0) throw appError(409, "CONFLICT");
    if (now - me.lastArrowAt < ARROW_GAME.minShotGapMs || now < me.frozenUntil - ARROW_GAME.waitSlackMs) throw appError(429, "RATE_LIMITED");
    const used = me.usedAt[kind];
    if (used !== undefined && now - used < ARROWS[kind].cooldownMs - ARROW_GAME.waitSlackMs) throw appError(429, "RATE_LIMITED");
    if (Math.hypot(shot.vx, shot.vy) > ARROW_GAME.maxSpeed) throw appError(400, "VALIDATION_FAILED", [{ path: "/vx", rule: "maximum" }]);
    me.lastSeq = shot.seq;
    me.lastArrowAt = now;
    me.arrows -= 1;
    if (kind !== "normal") me.usedAt[kind] = now;
    me.openArrows.push({ seq: shot.seq, kind });
    if (me.openArrows.length > ARROW_GAME.openShots) me.openArrows.shift();
    game.lastActivity = now;
    this.events?.publish([this.other(game, userId)], { type: "game.shot", gameId: game.id, seq: shot.seq, vx: shot.vx, vy: shot.vy, kind, ...(from ?? {}) });
    if (Object.values(game.players).every((p) => p.arrows === 0)) {
      game.finishAt = now + ARROW_GAME.lastArrowMs;
      // On the server, end it on time even if a phone never reports its last arrow (tests sweep by calling in).
      if (this.sweeper) setTimeout(() => this.sweep(), ARROW_GAME.lastArrowMs + 50).unref();
    }
  }

  /**
   * Arrow Duel: how arrow [seq] ended. Told by the phone of the archer it flew at ([by] "peer": "the other archer's
   * arrow struck me, or missed me"; since 2026-12-06, when archers can dodge, that phone knows where it really stood),
   * or, by an app from before, by the shooter's phone (no [by]). Each arrow counts once, whoever tells first; the damage
   * and the health points are the server's.
   */
  async arrowHit(userId: string, gameId: string, claim: { seq: number; part: ArrowPart; by?: "peer" }): Promise<GameView> {
    const game = this.find(userId, gameId);
    if (game.kind !== "arrow") throw appError(409, "CONFLICT");
    if (game.state !== "playing") return this.view(game, userId);
    const shooterId = claim.by === "peer" ? this.other(game, userId) : userId;
    const shooter = game.players[shooterId]!;
    const index = shooter.openArrows.findIndex((s) => s.seq === claim.seq);
    if (index < 0) throw appError(409, "CONFLICT");
    const { kind } = shooter.openArrows[index]!;
    // Only a bomb arrow hurts without striking.
    if (claim.part === "splash" && kind !== "bomb") throw appError(409, "CONFLICT");
    shooter.openArrows.splice(index, 1);
    if (claim.part === "miss") {
      this.finishIfDone(game);
      return this.view(game, userId);
    }
    const targetId = this.other(game, shooterId);
    const target = game.players[targetId]!;
    const now = this.now();
    target.hp = Math.max(0, target.hp - arrowDamage(kind, claim.part));
    // Health at 0 costs a life; the archer stands up again with full health while lives are left.
    if (target.hp === 0) {
      target.lives -= 1;
      if (target.lives > 0) target.hp = GAME.maxHp;
    }
    if (kind === "ice") target.frozenUntil = now + ARROW_GAME.freezeMs;
    game.lastActivity = now;
    const hit = { type: "game.hit" as const, gameId: game.id, seq: claim.seq, part: claim.part, hp: target.hp, lives: target.lives, kind, weapon: "bow" };
    this.events?.publish([targetId], { ...hit, target: "you" });
    this.events?.publish([shooterId], { ...hit, target: "peer" });
    if (target.lives === 0) this.end(game, shooterId, "won");
    else this.finishIfDone(game);
    return this.view(game, userId);
  }

  /** Arrow Duel: both archers shot every arrow and every arrow has landed. */
  private finishIfDone(game: Game, force = false) {
    if (game.state !== "playing" || game.finishAt === null) return;
    if (!force && Object.values(game.players).some((p) => p.openArrows.length > 0)) return;
    this.finishOnScore(game, "arrows");
  }

  /** More lives win, then more health; equal is a draw. */
  private finishOnScore(game: Game, reason: "arrows" | "time") {
    const [a, b] = [game.inviterId, game.inviteeId];
    const score = (p: Player) => p.lives * (GAME.maxHp + 1) + p.hp;
    const [sA, sB] = [score(game.players[a]!), score(game.players[b]!)];
    this.end(game, sA === sB ? null : sA > sB ? a : b, reason);
  }

  /** Ends invites nobody answered, games whose time is up and quiet games; forgets finished games after a while. */
  sweep() {
    const now = this.now();
    for (const game of [...this.byId.values()]) {
      if (game.state === "invited" && now - game.createdAt >= GAME.inviteTtlMs) this.end(game, null, "expired");
      else if (game.state === "playing" && game.endsAt !== null && now >= game.endsAt) this.finishOnScore(game, "time");
      else if (game.state === "playing" && game.finishAt !== null && now >= game.finishAt) this.finishIfDone(game, true);
      else if (game.state === "playing" && now - game.lastActivity >= GAME.idleMs) this.end(game, null, "idle");
      else if (game.state === "over" && game.endedAt !== null && now - game.endedAt >= GAME.keepOverMs) this.forget(game);
    }
  }

  private end(game: Game, winnerId: string | null, reason: GameEndReason) {
    game.state = "over";
    game.winnerId = winnerId;
    game.endReason = reason;
    game.endedAt = this.now();
    // A game won by play (not by the other leaving) draws a party, date or gift for the pair's bucket, or nothing
    // ("empty"), each a quarter of the time (D-34).
    if (winnerId !== null && reason !== "left") {
      const draw = this.drawTreat();
      game.treat = draw;
      if (draw !== "empty") void this.onTreat?.(game.connectionId, winnerId, this.other(game, winnerId), draw).catch(() => undefined);
    }
    this.changed(game);
  }

  /** Ends the games of a deleted user (D-41) without a winner; the other person is told. */
  dropUser(userId: string) {
    for (const game of [...this.byId.values()]) {
      if (game.inviterId !== userId && game.inviteeId !== userId) continue;
      this.forget(game);
      this.changed(game);
    }
  }

  private forget(game: Game) {
    this.byId.delete(game.id);
    if (this.byConnection.get(game.connectionId) === game) this.byConnection.delete(game.connectionId);
  }

  private changed(game: Game) {
    this.events?.publish([game.inviterId, game.inviteeId], { type: "game.changed", connectionId: game.connectionId });
  }

  private find(userId: string, gameId: string): Game {
    this.sweep();
    const game = this.byId.get(gameId);
    if (!game || (game.inviterId !== userId && game.inviteeId !== userId)) throw appError(404, "NOT_FOUND");
    return game;
  }

  /** A game of [kind] that was accepted and has not ended. */
  private running(userId: string, gameId: string, kind: GameKind): Game {
    const game = this.find(userId, gameId);
    if (game.kind !== kind || game.state !== "playing" || game.startsAt === null) throw appError(409, "CONFLICT");
    return game;
  }

  private other(game: Game, userId: string): string {
    return game.inviterId === userId ? game.inviteeId : game.inviterId;
  }

  private async requirePair(connectionId: string, userId: string): Promise<Pair> {
    const pair = await this.pair(connectionId, userId);
    if (!pair) throw appError(404, "NOT_FOUND");
    return pair;
  }

  private view(game: Game, userId: string): GameView {
    const peerId = this.other(game, userId);
    return {
      id: game.id,
      connectionId: game.connectionId,
      kind: game.kind,
      state: game.state,
      invitedByYou: game.inviterId === userId,
      seed: game.seed,
      yourHp: game.players[userId]!.hp,
      peerHp: game.players[peerId]!.hp,
      yourLives: game.players[userId]!.lives,
      peerLives: game.players[peerId]!.lives,
      yourArrows: game.players[userId]!.arrows,
      peerArrows: game.players[peerId]!.arrows,
      peerUsername: game.usernames[peerId] ?? "",
      winner: game.winnerId === null ? null : game.winnerId === userId ? "you" : "peer",
      endReason: game.endReason,
      treat: game.treat,
      startsAt: game.startsAt === null ? null : new Date(game.startsAt).toISOString(),
      endsAt: game.endsAt === null ? null : new Date(game.endsAt).toISOString(),
    };
  }
}

function newPlayer(kind: GameKind): Player {
  return {
    hp: GAME.maxHp,
    lives: GAME.livesPerPlayer,
    lastSeq: 0,
    downUntil: 0,
    lastShotAt: { pistol: 0, rifle: 0 },
    open: [],
    arrows: kind === "arrow" ? ARROW_GAME.arrowsPerPlayer : 0,
    lastArrowAt: 0,
    openArrows: [],
    usedAt: {},
    frozenUntil: 0,
  };
}

/** Damage of one arrow hit; the app shows the same numbers (domain/game/arrow/ArrowPhysics.kt). */
export function arrowDamage(kind: ArrowKind, part: ArrowPart): number {
  if (part === "miss") return 0;
  if (part === "splash") return ARROW_GAME.splashDamage;
  return Math.round(ARROW_GAME.damage[part] * ARROWS[kind].mult);
}

function finite(...values: number[]): boolean {
  return values.every((v) => typeof v === "number" && Number.isFinite(v));
}

/** Inside the map, with a few metres to spare (a jetpack may rise a little above the top). */
function onMap(x: number, y: number): boolean {
  return finite(x, y) && x >= -4 && x <= GAME.mapWidth + 4 && y >= -4 && y <= GAME.mapHeight + 8;
}

/** Inside Arrow Duel's field, with room for a jetpack and a little to spare. */
function onField(x: number, y: number): boolean {
  return finite(x, y) && x >= -4 && x <= ARROW_GAME.fieldWidth + 4 && y >= -4 && y <= ARROW_GAME.fieldHeight + 4;
}

/** The pair lookup from the database: the connection must include [userId]. */
export function prismaPairs(prisma: PrismaClient): PairLookup {
  return async (connectionId, userId) => {
    const c = await prisma.connection.findFirst({
      where: { id: connectionId, OR: [{ userAId: userId }, { userBId: userId }] },
      include: { userA: { select: { id: true, username: true } }, userB: { select: { id: true, username: true } } },
    });
    if (!c) return null;
    const peer = c.userAId === userId ? c.userB : c.userA;
    return { peerId: peer.id, peerUsername: peer.username };
  };
}
