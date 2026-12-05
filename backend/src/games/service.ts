import { randomInt, randomUUID } from "node:crypto";
import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { EventPublisher } from "../realtime/events.js";
import type { PushService } from "../push/service.js";
import { TREAT_KINDS, type TreatKind } from "../treats/service.js";

/**
 * Arrow Duel (owner 2026-12-04, D-33), since 2026-12-05 a jetpack gun duel (owner: "Mini Militia jaisa gun, udna and
 * ground", with a pistol and a rifle, a big map and two joysticks): a live game between two paired people. The server
 * only referees and relays: it keeps each game in memory (nothing in the database, nothing in backups), passes each
 * player's movement and shots to the other phone at once (WebSocket frames, docs/14 §10), and owns the health, the
 * lives and the winner. Each player has 10 lives of 100 health; at 0 a life is lost and the player comes back after
 * a short wait. A game ends when someone has lost every life, when its time is up (more lives win, then more health;
 * equal is a draw), when someone leaves, or when it goes quiet; a server restart ends every game.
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
  /** How long a game lasts after the countdown. */
  roundMs: 6 * 60_000,
  /** Health of one life. */
  maxHp: 100,
  /** Lives each player has in one game (owner 2026-12-04). */
  livesPerPlayer: 10,
  /** After losing a life a player is down this long; hits on them are not counted meanwhile. */
  respawnMs: 2_500,
  /** Shots remembered per player for hit claims. */
  openShots: 64,
  /** Shots reach the server with uneven network delays: a weapon's gap is checked at this share of it. */
  gapSlack: 0.5,
  /** Allowance for the phones' clocks and network delay around the start and a comeback. */
  clockSlackMs: 800,
  /** The map in metres (the app's domain/game/Map.kt); positions outside it (with a margin) are refused. */
  mapWidth: 72,
  mapHeight: 32,
} as const;

/** The two guns (owner 2026-12-05: pistol and rifle): the time between shots and the damage per body part. */
export const WEAPONS = {
  pistol: { gapMs: 300, damage: { head: 30, body: 18, legs: 12 } },
  rifle: { gapMs: 110, damage: { head: 14, body: 9, legs: 6 } },
} as const;

export type Weapon = keyof typeof WEAPONS;
export type HitPart = "head" | "body" | "legs";
export type GameState = "invited" | "playing" | "over";
export type GameEndReason = "won" | "time" | "left" | "declined" | "cancelled" | "expired" | "idle";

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
  /** Down after losing a life until then. */
  downUntil: number;
  lastShotAt: Record<Weapon, number>;
  /** Shots that may still claim a hit, with their weapon. */
  open: { seq: number; weapon: Weapon }[];
  lastSeq: number;
}

interface Game {
  id: string;
  connectionId: string;
  inviterId: string;
  inviteeId: string;
  usernames: Record<string, string>;
  state: GameState;
  /** Layout of the map; the same on both phones. */
  seed: number;
  players: Record<string, Player>;
  winnerId: string | null;
  endReason: GameEndReason | null;
  createdAt: number;
  startsAt: number | null;
  /** When the time is up. */
  endsAt: number | null;
  lastActivity: number;
  endedAt: number | null;
  /** What the loser owes the winner (D-34), drawn when the game was won. */
  treat: TreatDraw | null;
}

export interface GameView {
  id: string;
  connectionId: string;
  state: GameState;
  /** True for the person who sent the invite; they start on the left of the map. */
  invitedByYou: boolean;
  seed: number;
  yourHp: number;
  peerHp: number;
  yourLives: number;
  peerLives: number;
  peerUsername: string;
  /** Who won: "you" or "peer"; null while it runs, and when it ended without a winner (a draw, declined, expired, idle). */
  winner: "you" | "peer" | null;
  endReason: GameEndReason | null;
  /** Party, date, gift or empty: the draw for a won game (D-34). */
  treat: TreatDraw | null;
  /** When play may begin (after the countdown); null before acceptance. */
  startsAt: string | null;
  /** When the time is up; null before acceptance. */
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
      endsAt: null,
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
    game.endsAt = game.startsAt + GAME.roundMs;
    game.lastActivity = now;
    // On the server, end it on time even when nobody calls in (tests sweep by calling in).
    if (this.sweeper) setTimeout(() => this.sweep(), game.endsAt - now + 50).unref();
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

  /** Where a player is, how fast they move and where they aim: passed to the other phone at once. */
  move(userId: string, gameId: string, move: Move): void {
    const game = this.running(userId, gameId);
    if (!onMap(move.x, move.y) || !finite(move.vx, move.vy, move.aim) || Math.hypot(move.vx, move.vy) > 60) {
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
    const game = this.running(userId, gameId);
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
    const hit = { type: "game.hit" as const, gameId: game.id, seq: claim.seq, part: claim.part, hp: target.hp, lives: target.lives, weapon };
    this.events?.publish([targetId], { ...hit, target: "you" });
    this.events?.publish([userId], { ...hit, target: "peer" });
    if (target.lives === 0) this.end(game, userId, "won");
    return this.view(game, userId);
  }

  /** Time is up: more lives win, then more health; equal is a draw. */
  private finishOnTime(game: Game) {
    const [a, b] = [game.inviterId, game.inviteeId];
    const score = (p: Player) => p.lives * (GAME.maxHp + 1) + p.hp;
    const [sA, sB] = [score(game.players[a]!), score(game.players[b]!)];
    this.end(game, sA === sB ? null : sA > sB ? a : b, "time");
  }

  /** Ends invites nobody answered, games whose time is up and quiet games; forgets finished games after a while. */
  sweep() {
    const now = this.now();
    for (const game of [...this.byId.values()]) {
      if (game.state === "invited" && now - game.createdAt >= GAME.inviteTtlMs) this.end(game, null, "expired");
      else if (game.state === "playing" && game.endsAt !== null && now >= game.endsAt) this.finishOnTime(game);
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
    if (winnerId !== null && (reason === "won" || reason === "time")) {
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

  /** A game that was accepted and has not ended. */
  private running(userId: string, gameId: string): Game {
    const game = this.find(userId, gameId);
    if (game.state !== "playing" || game.startsAt === null) throw appError(409, "CONFLICT");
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
      peerUsername: game.usernames[peerId] ?? "",
      winner: game.winnerId === null ? null : game.winnerId === userId ? "you" : "peer",
      endReason: game.endReason,
      treat: game.treat,
      startsAt: game.startsAt === null ? null : new Date(game.startsAt).toISOString(),
      endsAt: game.endsAt === null ? null : new Date(game.endsAt).toISOString(),
    };
  }
}

function newPlayer(): Player {
  return { hp: GAME.maxHp, lives: GAME.livesPerPlayer, downUntil: 0, lastShotAt: { pistol: 0, rifle: 0 }, open: [], lastSeq: 0 };
}

function finite(...values: number[]): boolean {
  return values.every((v) => typeof v === "number" && Number.isFinite(v));
}

/** Inside the map, with a few metres to spare (a jetpack may rise a little above the top). */
function onMap(x: number, y: number): boolean {
  return finite(x, y) && x >= -4 && x <= GAME.mapWidth + 4 && y >= -4 && y <= GAME.mapHeight + 8;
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
