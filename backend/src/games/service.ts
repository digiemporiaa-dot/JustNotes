import { randomInt, randomUUID } from "node:crypto";
import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { EventPublisher } from "../realtime/events.js";
import type { PushService } from "../push/service.js";
import { TREAT_KINDS, type TreatKind } from "../treats/service.js";

/**
 * Arrow Duel (owner 2026-12-04, D-33): a live archery game between two paired people. The server only referees and
 * relays: it keeps each game in memory (nothing in the database, nothing in backups), passes each shot to the other
 * phone at once, and owns the health points, the lives and the winner. Each archer has 10 lives and 100 arrows (owner
 * 2026-12-04): health at 0 costs a life and the archer stands up again with full health. A game ends when someone has
 * lost every life, when both have shot every arrow and the last ones have landed (more lives win, then more health;
 * equal is a draw), when someone leaves, or when it goes quiet; a server restart ends every game.
 */
export const GAME = {
  /** An invite nobody answered ends after this. */
  inviteTtlMs: 60_000,
  /** A game with no shot or hit for this long ends. */
  idleMs: 120_000,
  /** Finished games are kept this long so both phones can read the result. */
  keepOverMs: 5 * 60_000,
  /** Countdown between accepting and the first allowed shot. */
  countdownMs: 3_000,
  /**
   * The bow needs this long between two shots. The app waits 1.1 s, but shots reach the server with uneven network
   * delays, so the server allows less; a shot refused here never reaches the other phone.
   */
  minShotGapMs: 600,
  /** The same slack for a special arrow's own wait and for the ice freeze. */
  waitSlackMs: 1_500,
  /** Health of one life. */
  maxHp: 100,
  /** Lives each archer has in one game (owner 2026-12-04). */
  livesPerPlayer: 10,
  damage: { head: 34, body: 20, legs: 12 } as const,
  /** Arrow launch speed limit, world units per second (the app's own limit is lower). */
  maxSpeed: 60,
  /** Arrows each archer has in one game (owner 2026-12-04; was 15). */
  arrowsPerPlayer: 100,
  /** After the last arrow of both archers, the game ends at the latest this long later (an arrow flies at most 8 s). */
  lastArrowMs: 9_000,
  /** Shots remembered per player for hit claims. */
  openShots: 16,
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

/** What a won duel draws for the buckets (owner 2026-12-04): a party, a date, a gift or nothing, 25 % each. */
export const TREAT_DRAWS = [...TREAT_KINDS, "empty"] as const;
export type TreatDraw = (typeof TREAT_DRAWS)[number];
/** Where an arrow ended: a body part, "splash" (a bomb nearby) or "miss" (no damage; lets the game end on time). */
export type HitPart = keyof typeof GAME.damage | "splash" | "miss";
export type GameState = "invited" | "playing" | "over";
export type GameEndReason = "won" | "arrows" | "left" | "declined" | "cancelled" | "expired" | "idle";

/** The two people on a connection, as seen by one of them. */
export interface Pair {
  peerId: string;
  peerUsername: string;
}

export type PairLookup = (connectionId: string, userId: string) => Promise<Pair | null>;

interface Player {
  hp: number;
  /** Lives left, counting the one being played. */
  lives: number;
  /** Arrows not yet shot. */
  arrows: number;
  lastShotAt: number;
  /** Shots that may still claim a hit, with their arrow kind. */
  open: { seq: number; kind: ArrowKind }[];
  lastSeq: number;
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
  state: GameState;
  /** Layout and wind of the field; the same on both phones. */
  seed: number;
  players: Record<string, Player>;
  winnerId: string | null;
  endReason: GameEndReason | null;
  createdAt: number;
  startsAt: number | null;
  lastActivity: number;
  endedAt: number | null;
  /** Both archers are out of arrows: the game ends by health points at this time at the latest. */
  finishAt: number | null;
  /** What the loser owes the winner (D-34), picked when the game was won. */
  treat: TreatDraw | null;
}

export interface GameView {
  id: string;
  connectionId: string;
  state: GameState;
  /** True for the person who sent the invite; they stand on the left of the field. */
  invitedByYou: boolean;
  seed: number;
  yourHp: number;
  peerHp: number;
  yourLives: number;
  peerLives: number;
  /** Arrows each still has to shoot. */
  yourArrows: number;
  peerArrows: number;
  peerUsername: string;
  /** Who won: "you" or "peer"; null while it runs, and when it ended without a winner (a draw, declined, expired, idle). */
  winner: "you" | "peer" | null;
  endReason: GameEndReason | null;
  /** Party, date or gift: what the loser owes the winner (D-34); only for a game won on health or at 0. */
  treat: TreatDraw | null;
  /** When shooting may begin (after the countdown); null before acceptance. */
  startsAt: string | null;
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
  async invite(userId: string, connectionId: string): Promise<GameView> {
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
      usernames: { [pair.peerId]: pair.peerUsername, [userId]: me },
      state: "invited",
      seed: randomInt(1, 2 ** 31 - 1),
      players: { [userId]: newPlayer(), [pair.peerId]: newPlayer() },
      winnerId: null,
      endReason: null,
      createdAt: now,
      startsAt: null,
      lastActivity: now,
      endedAt: null,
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

  /** A shot left this phone's bow: passed to the other phone at once. */
  async shot(userId: string, gameId: string, shot: { seq: number; vx: number; vy: number; kind?: ArrowKind }): Promise<void> {
    const kind = shot.kind ?? "normal";
    const game = this.find(userId, gameId);
    const now = this.now();
    if (game.state !== "playing" || game.startsAt === null || now < game.startsAt) throw appError(409, "CONFLICT");
    const me = game.players[userId]!;
    if (shot.seq <= me.lastSeq || me.arrows === 0) throw appError(409, "CONFLICT");
    if (now - me.lastShotAt < GAME.minShotGapMs || now < me.frozenUntil - GAME.waitSlackMs) throw appError(429, "RATE_LIMITED");
    const used = me.usedAt[kind];
    if (used !== undefined && now - used < ARROWS[kind].cooldownMs - GAME.waitSlackMs) throw appError(429, "RATE_LIMITED");
    if (Math.hypot(shot.vx, shot.vy) > GAME.maxSpeed) throw appError(400, "VALIDATION_FAILED", [{ path: "/vx", rule: "maximum" }]);
    me.lastSeq = shot.seq;
    me.lastShotAt = now;
    me.arrows -= 1;
    if (kind !== "normal") me.usedAt[kind] = now;
    me.open.push({ seq: shot.seq, kind });
    if (me.open.length > GAME.openShots) me.open.shift();
    game.lastActivity = now;
    this.events?.publish([this.other(game, userId)], { type: "game.shot", gameId: game.id, seq: shot.seq, vx: shot.vx, vy: shot.vy, kind });
    if (Object.values(game.players).every((p) => p.arrows === 0)) {
      game.finishAt = now + GAME.lastArrowMs;
      // On the server, end it on time even if a phone never reports its last arrow (tests sweep by calling in).
      if (this.sweeper) setTimeout(() => this.sweep(), GAME.lastArrowMs + 50).unref();
    }
  }

  /**
   * The shooter's phone says its arrow [seq] hit the other person in [part]. Each shot counts once; the damage and
   * the health points are the server's.
   */
  async hit(userId: string, gameId: string, claim: { seq: number; part: HitPart }): Promise<GameView> {
    const game = this.find(userId, gameId);
    if (game.state !== "playing") return this.view(game, userId);
    const me = game.players[userId]!;
    const index = me.open.findIndex((s) => s.seq === claim.seq);
    if (index < 0) throw appError(409, "CONFLICT");
    const { kind } = me.open[index]!;
    // Only a bomb arrow hurts without striking.
    if (claim.part === "splash" && kind !== "bomb") throw appError(409, "CONFLICT");
    me.open.splice(index, 1);
    if (claim.part === "miss") {
      this.finishIfDone(game);
      return this.view(game, userId);
    }
    const targetId = this.other(game, userId);
    const target = game.players[targetId]!;
    const now = this.now();
    target.hp = Math.max(0, target.hp - damageOf(kind, claim.part));
    // Health at 0 costs a life; the archer stands up again with full health while lives are left.
    if (target.hp === 0) {
      target.lives -= 1;
      if (target.lives > 0) target.hp = GAME.maxHp;
    }
    if (kind === "ice") target.frozenUntil = now + GAME.freezeMs;
    game.lastActivity = now;
    this.events?.publish([targetId], { type: "game.hit", gameId: game.id, seq: claim.seq, part: claim.part, hp: target.hp, lives: target.lives, kind });
    if (target.lives === 0) this.end(game, userId, "won");
    else this.finishIfDone(game);
    return this.view(game, userId);
  }

  /** Both archers shot every arrow and every arrow has landed: more lives win, then more health; equal is a draw. */
  private finishIfDone(game: Game, force = false) {
    if (game.state !== "playing" || game.finishAt === null) return;
    if (!force && Object.values(game.players).some((p) => p.open.length > 0)) return;
    const [a, b] = [game.inviterId, game.inviteeId];
    const score = (p: Player) => p.lives * (GAME.maxHp + 1) + p.hp;
    const [sA, sB] = [score(game.players[a]!), score(game.players[b]!)];
    this.end(game, sA === sB ? null : sA > sB ? a : b, "arrows");
  }

  /** Ends invites nobody answered and quiet games; forgets finished games after a while. */
  sweep() {
    const now = this.now();
    for (const game of [...this.byId.values()]) {
      if (game.state === "invited" && now - game.createdAt >= GAME.inviteTtlMs) this.end(game, null, "expired");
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
    if (winnerId !== null && (reason === "won" || reason === "arrows")) {
      const draw = this.drawTreat();
      game.treat = draw;
      if (draw !== "empty") void this.onTreat?.(game.connectionId, winnerId, this.other(game, winnerId), draw).catch(() => undefined);
    }
    this.changed(game);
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
    };
  }
}

function newPlayer(): Player {
  return { hp: GAME.maxHp, lives: GAME.livesPerPlayer, arrows: GAME.arrowsPerPlayer, lastShotAt: 0, open: [], lastSeq: 0, usedAt: {}, frozenUntil: 0 };
}

/** Damage of one hit; the app shows the same numbers (domain/game/ArrowPhysics.kt). */
export function damageOf(kind: ArrowKind, part: HitPart): number {
  if (part === "miss") return 0;
  if (part === "splash") return GAME.splashDamage;
  return Math.round(GAME.damage[part] * ARROWS[kind].mult);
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
