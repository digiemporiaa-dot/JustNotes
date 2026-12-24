import { randomUUID } from "node:crypto";
import type { Call, PrismaClient, Prisma } from "../generated/prisma/client.js";
import { type AppError, appError } from "../errors.js";
import type { MediaGateway, MediaWebhookEvent } from "./media.js";
import type { PushService } from "../push/service.js";
import type { EventPublisher } from "../realtime/events.js";
import type { SettingsService } from "../settings/service.js";

const SECOND = 1000;

/** "talk" is the walkie-talkie (D-26): live one-way audio from the caller, at most [TALK_MAX_MS]. */
export type CallKind = "video" | "voice" | "talk";
export type EndReason = "hangup" | "network_lost" | "error";
const LIVE = ["ringing", "accepted", "active"] as const;

/** Caller and callee must join within this time after acceptance, or the call fails (docs/08 §4.1). */
export const JOIN_TIMEOUT_MS = 30 * SECOND;

/** An active call whose LiveKit room is gone or empty for this long is ended by the server ([CallService.endOrphaned]). */
export const ORPHAN_GRACE_MS = 60 * SECOND;

/** Walkie-talkie: how long the other phone has to wake up and join before the message is given up. */
export const TALK_WAIT_MS = 25 * SECOND;
/** Walkie-talkie: longest a message may last (D-26: 10 s), counted from when the other phone accepted. */
export const TALK_MAX_MS = 10 * SECOND;
/** Time for both phones to connect after the accept, before the 10 s are over for the server. */
const TALK_CONNECT_GRACE_MS = 8 * SECOND;

export interface CallView {
  id: string;
  kind: CallKind;
  status: string;
  role: "caller" | "callee";
  peer: { id: string; username: string };
  createdAt: Date;
  acceptedAt: Date | null;
  endedAt: Date | null;
  endReason: string | null;
}

export interface JoinInfo {
  callId: string;
  livekitUrl: string;
  livekitToken: string;
  maxVideoQuality: string;
  ringTimeoutSeconds: number;
}

export class CallService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly media: MediaGateway | null,
    private readonly ringTimeoutSeconds: number,
    private readonly now: () => Date = () => new Date(),
    private readonly push: PushService | null = null,
    private readonly events: EventPublisher | null = null,
    /** Admin Console settings; without it the constructor's ring timeout and 1080p apply. */
    private readonly settings: SettingsService | null = null,
  ) {}

  /**
   * Called when a video or voice call ends unanswered (ring timeout, or the caller gave up while it
   * rang), so the chat can show a "Missed call" line. Set by the server; never for the walkie-talkie.
   */
  onMissed: ((call: { connectionId: string; callerUserId: string; kind: "video" | "voice" }) => void) | null = null;

  /** When each active call was first seen with nobody in its LiveKit room ([endOrphaned]). */
  private readonly orphanSince = new Map<string, number>();

  /** The call is over before the other person answered: their phone stops ringing, and the chat says "Missed call". */
  private stopRinging(call: Call) {
    this.notify(call.calleeUserId, { t: "call_end", id: call.id });
    this.missed(call);
  }

  private missed(call: Call) {
    if (call.kind !== "video" && call.kind !== "voice") return;
    try {
      this.onMissed?.({ connectionId: call.connectionId, callerUserId: call.callerUserId, kind: call.kind });
    } catch {
      // The chat line is best effort.
    }
  }

  private async ringSeconds(): Promise<number> {
    return this.settings ? this.settings.get("call.ring_timeout_seconds") : this.ringTimeoutSeconds;
  }

  /** Tells both parties' open apps that this call changed; they re-read it over the API. */
  private changed(call: Pick<Call, "id" | "callerUserId" | "calleeUserId">) {
    this.events?.publish([call.callerUserId, call.calleeUserId], { type: "call.changed", callId: call.id });
  }

  /** Fire-and-forget push; failures are logged inside PushService and never affect the call. */
  private notify(userId: string, payload: { t: "call" | "talk" | "call_end"; id: string }) {
    if (!this.push) return;
    const push = this.push;
    void this.ringSeconds()
      .then((ttlSeconds) => push.notifyUser(userId, payload, { highPriority: true, ttlSeconds }))
      .catch(() => undefined);
  }

  /** Starts a call to the connected peer. The caller joins the room while it rings (faster setup). */
  async start(userId: string, connectionId: string, kind: CallKind): Promise<JoinInfo> {
    const media = this.requireMedia();
    const connection = await this.prisma.connection.findUnique({ where: { id: connectionId } });
    if (!connection || (connection.userAId !== userId && connection.userBId !== userId)) throw appError(404, "NOT_FOUND");
    const calleeUserId = connection.userAId === userId ? connection.userBId : connection.userAId;
    const callee = await this.prisma.user.findUnique({ where: { id: calleeUserId } });
    if (!callee || callee.status !== "active") throw appError(404, "NOT_FOUND");

    // Quick checks first, so a busy call fails before a room is made.
    const before = await this.liveCallOfEither(userId, calleeUserId);
    if (before) throw this.busy(before, userId, connectionId, kind);

    const room = `call_${randomUUID()}`;
    try {
      await media.createRoom(room, kind === "talk" ? (TALK_WAIT_MS + TALK_MAX_MS) / SECOND + 30 : (await this.ringSeconds()) + 30, kind === "video");
    } catch {
      throw appError(503, "MEDIA_UNAVAILABLE");
    }

    let call: Call;
    try {
      call = await this.prisma.$transaction(async (tx) => {
        // One call start at a time for each of the two people (owner 2026-11-22: four people sending a
        // walkie-talkie to one person at the same moment must not create four calls). Locks are taken in a
        // fixed order, so two starts never wait on each other in a circle.
        for (const id of [userId, calleeUserId].sort()) {
          await tx.$queryRaw`SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(${id}, 0))`;
        }
        const live = await tx.call.findFirst({ where: { status: { in: [...LIVE] }, OR: this.involving(userId, calleeUserId) } });
        if (live) throw this.busy(live, userId, connectionId, kind);
        return tx.call.create({
          data: { connectionId, callerUserId: userId, calleeUserId, kind, livekitRoom: room, status: "ringing", createdAt: this.now() },
        });
      });
    } catch (err) {
      await media.deleteRoom(room).catch(() => undefined);
      // The partial unique index refused a second live call (both users called at once).
      if ((err as { code?: string }).code === "P2002") {
        const live = await this.liveCallFor(connectionId);
        if (live) throw this.inProgress(live.id);
      }
      throw err;
    }
    this.notify(calleeUserId, { t: kind === "talk" ? "talk" : "call", id: call.id });
    this.changed(call);
    return this.joinInfo(call, userId);
  }

  /** The user's ringing/accepted/active call, if any. Polled by the app until live push exists. */
  async current(userId: string): Promise<CallView | null> {
    const call = await this.prisma.call.findFirst({
      where: { status: { in: [...LIVE] }, OR: [{ callerUserId: userId }, { calleeUserId: userId }] },
      include: { caller: true, callee: true },
      orderBy: { createdAt: "desc" },
    });
    return call ? this.view(call, userId) : null;
  }

  async get(userId: string, callId: string): Promise<CallView> {
    const call = await this.prisma.call.findUnique({ where: { id: callId }, include: { caller: true, callee: true } });
    if (!call || (call.callerUserId !== userId && call.calleeUserId !== userId)) throw appError(404, "NOT_FOUND");
    return this.view(call, userId);
  }

  async accept(userId: string, callId: string): Promise<JoinInfo> {
    this.requireMedia();
    const call = await this.transition(callId, userId, "callee", ["ringing"], { status: "accepted", acceptedAt: this.now() });
    this.changed(call);
    return this.joinInfo(call, userId);
  }

  async decline(userId: string, callId: string): Promise<void> {
    const call = await this.transition(callId, userId, "callee", ["ringing"], { status: "declined", endedAt: this.now() });
    this.changed(call);
    await this.closeRoom(call);
  }

  async cancel(userId: string, callId: string): Promise<void> {
    const call = await this.transition(callId, userId, "caller", ["ringing"], { status: "cancelled", endedAt: this.now() });
    this.changed(call);
    await this.closeRoom(call);
    this.stopRinging(call);
  }

  /** Either participant hangs up. Idempotent: ending an already-ended call is a no-op. */
  async end(userId: string, callId: string, reason: EndReason): Promise<void> {
    const seen = await this.prisma.call.findUnique({ where: { id: callId } });
    if (!seen || (seen.callerUserId !== userId && seen.calleeUserId !== userId)) throw appError(404, "NOT_FOUND");
    const byCaller = seen.callerUserId === userId;
    // Hanging up before the other side answered is a cancel/decline, not a completed call.
    const call = await this.finishLive(callId, reason, byCaller ? "cancelled" : "declined");
    if (!call) return;
    await this.closeRoom(call);
    if (call.status === "ringing" && byCaller) this.stopRinging(call);
  }

  /**
   * Ends a call that is still on: [ifRinging] when nobody had answered yet, else "ended". Returns the call as it was before,
   * or null when it was over already. Written only while the call is still in the status that was read, and read again if it
   * changed meanwhile: else an accept in between became "cancelled", with a false missed call.
   */
  private async finishLive(callId: string, endReason: string, ifRinging: "cancelled" | "declined" | "missed"): Promise<Call | null> {
    for (let attempt = 0; attempt < 3; attempt++) {
      const call = await this.prisma.call.findUnique({ where: { id: callId } });
      if (!call || !(LIVE as readonly string[]).includes(call.status)) return null;
      const r = await this.prisma.call.updateMany({
        where: { id: callId, status: call.status },
        data: { status: call.status === "ringing" ? ifRinging : "ended", endReason, endedAt: this.now() },
      });
      if (r.count !== 1) continue;
      this.changed(call);
      return call;
    }
    return null;
  }

  /** Fresh join token for an ongoing call (e.g. after the app process restarted). */
  async token(userId: string, callId: string): Promise<JoinInfo> {
    this.requireMedia();
    const call = await this.prisma.call.findUnique({ where: { id: callId } });
    if (!call || (call.callerUserId !== userId && call.calleeUserId !== userId)) throw appError(404, "NOT_FOUND");
    const allowed = call.status === "accepted" || call.status === "active" || (call.status === "ringing" && call.callerUserId === userId);
    if (!allowed) throw appError(409, "CALL_NOT_ACTIVE");
    return this.joinInfo(call, userId);
  }

  async saveDiagnostics(userId: string, callId: string, summary: Prisma.InputJsonValue): Promise<void> {
    const call = await this.prisma.call.findUnique({ where: { id: callId } });
    if (!call || (call.callerUserId !== userId && call.calleeUserId !== userId)) throw appError(404, "NOT_FOUND");
    await this.prisma.callDiagnostic.upsert({
      where: { callId_userId: { callId, userId } },
      create: { callId, userId, summary },
      update: { summary },
    });
  }

  /** LiveKit webhooks keep the server's view honest when apps cannot report (docs/08 §6). */
  async handleWebhook(e: MediaWebhookEvent): Promise<void> {
    if (!e.roomName) return;
    const call = await this.prisma.call.findUnique({ where: { livekitRoom: e.roomName } });
    if (!call) return;
    const now = this.now();
    if (e.event === "participant_joined" && call.status === "accepted" && e.participantIdentity === call.calleeUserId) {
      const r = await this.prisma.call.updateMany({ where: { id: call.id, status: "accepted" }, data: { status: "active", activeAt: now } });
      if (r.count === 1) this.changed(call);
    } else if (e.event === "room_finished") {
      // While it rings only the caller is in the room: their phone died or lost its network before they hung up.
      const before = await this.finishLive(call.id, "room_finished", "missed");
      if (before?.status === "ringing") this.stopRinging(before);
    }
  }

  /** Ends calls nobody answered and accepted calls nobody joined. Run every few seconds. */
  async sweep(): Promise<number> {
    const now = this.now().getTime();
    const ringingBefore = new Date(now - (await this.ringSeconds()) * SECOND);
    const acceptedBefore = new Date(now - JOIN_TIMEOUT_MS);
    const talk = { kind: "talk" };
    const notTalk = { kind: { not: "talk" } };
    const stale = await this.prisma.call.findMany({
      where: {
        OR: [
          { ...notTalk, status: "ringing", createdAt: { lt: ringingBefore } },
          { ...notTalk, status: "accepted", acceptedAt: { lt: acceptedBefore } },
          // Walkie-talkie: a short wait for the other phone, then at most 10 s of sound (D-26). The apps
          // stop by themselves; this is the server's own limit.
          { ...talk, status: "ringing", createdAt: { lt: new Date(now - TALK_WAIT_MS) } },
          { ...talk, status: { in: ["accepted", "active"] }, acceptedAt: { lt: new Date(now - TALK_MAX_MS - TALK_CONNECT_GRACE_MS) } },
        ],
      },
    });
    // LiveKit's "joined" webhook can get lost; two people in the room are proof enough that the call is on.
    const joined = stale.some((c) => c.status === "accepted" && c.kind !== "talk") ? await this.peopleInRooms() : null;
    for (const call of stale) {
      if (call.status === "accepted" && call.kind !== "talk" && (joined?.get(call.livekitRoom) ?? 0) >= 2) {
        const r = await this.prisma.call.updateMany({ where: { id: call.id, status: "accepted" }, data: { status: "active", activeAt: new Date(now) } });
        if (r.count === 1) this.changed(call);
        continue;
      }
      const missed = call.status === "ringing";
      const overLimit = call.kind === "talk" && !missed;
      const r = await this.prisma.call.updateMany({
        where: { id: call.id, status: call.status },
        data: { status: missed ? "missed" : overLimit ? "ended" : "failed", endReason: overLimit ? "talk_limit" : "timeout", endedAt: new Date(now) },
      });
      if (r.count === 1) {
        this.changed(call);
        await this.closeRoom(call);
        if (missed) this.stopRinging(call);
      }
    }
    return stale.length;
  }

  /** How many people are in each LiveKit room; null when LiveKit cannot be asked. */
  private async peopleInRooms(): Promise<Map<string, number> | null> {
    return (await this.media?.liveRooms?.().catch(() => null)) ?? null;
  }

  /**
   * Ends active video and voice calls whose LiveKit room is gone, or has had nobody in it, for [ORPHAN_GRACE_MS]. LiveKit's
   * room_finished webhook normally ends a call; it never arrives when LiveKit restarts during one, and then both people
   * stayed "busy" for ever. Does nothing while LiveKit cannot be reached, so an outage alone never ends a call. Run every
   * 30 seconds.
   */
  async endOrphaned(): Promise<number> {
    const active = await this.prisma.call.findMany({ where: { kind: { not: "talk" }, status: "active" } });
    const ids = new Set(active.map((c) => c.id));
    for (const id of [...this.orphanSince.keys()]) if (!ids.has(id)) this.orphanSince.delete(id);
    if (active.length === 0) return 0;
    const rooms = await this.peopleInRooms();
    if (!rooms) return 0;
    const now = this.now().getTime();
    let ended = 0;
    for (const call of active) {
      if ((rooms.get(call.livekitRoom) ?? 0) > 0) {
        this.orphanSince.delete(call.id);
        continue;
      }
      const since = this.orphanSince.get(call.id);
      if (since === undefined) {
        this.orphanSince.set(call.id, now);
        continue;
      }
      if (now - since < ORPHAN_GRACE_MS) continue;
      this.orphanSince.delete(call.id);
      const r = await this.prisma.call.updateMany({ where: { id: call.id, status: "active" }, data: { status: "ended", endReason: "room_gone", endedAt: new Date(now) } });
      if (r.count !== 1) continue;
      ended++;
      this.changed(call);
      await this.closeRoom(call);
    }
    return ended;
  }

  // ---------------------------------------------------------------------------------------------

  private async transition(
    callId: string,
    userId: string,
    role: "caller" | "callee",
    from: string[],
    data: Prisma.CallUpdateManyMutationInput,
  ): Promise<Call> {
    const call = await this.prisma.call.findUnique({ where: { id: callId } });
    const owner = role === "caller" ? call?.callerUserId : call?.calleeUserId;
    if (!call || owner !== userId) throw appError(404, "NOT_FOUND");
    // Conditional update: a cancel racing an accept cannot both win.
    const r = await this.prisma.call.updateMany({ where: { id: callId, status: { in: from } }, data });
    if (r.count !== 1) throw appError(409, "CALL_NOT_ACTIVE");
    return this.prisma.call.findUniqueOrThrow({ where: { id: callId } });
  }

  private async closeRoom(call: Call) {
    // Best effort: LiveKit also closes empty rooms by itself after a short timeout.
    await this.media?.deleteRoom(call.livekitRoom).catch(() => undefined);
  }

  private async joinInfo(call: Call, userId: string): Promise<JoinInfo> {
    const media = this.requireMedia();
    const user = await this.prisma.user.findUniqueOrThrow({ where: { id: userId } });
    let livekitToken: string;
    try {
      // In a walkie-talkie message only the caller speaks: the other phone gets a listen-only token.
      livekitToken = await media.joinToken(userId, user.username, call.livekitRoom, call.kind === "talk" && call.calleeUserId === userId);
    } catch {
      throw appError(503, "MEDIA_UNAVAILABLE");
    }
    return {
      callId: call.id,
      livekitUrl: media.publicUrl,
      livekitToken,
      maxVideoQuality: this.settings ? await this.settings.get("call.max_video_quality") : "1080p",
      ringTimeoutSeconds: await this.ringSeconds(),
    };
  }

  /** The live call of either person, if any. */
  private liveCallOfEither(userId: string, otherUserId: string) {
    return this.prisma.call.findFirst({ where: { status: { in: [...LIVE] }, OR: this.involving(userId, otherUserId) } });
  }

  private involving(userId: string, otherUserId: string) {
    return [{ callerUserId: userId }, { calleeUserId: userId }, { callerUserId: otherUserId }, { calleeUserId: otherUserId }];
  }

  /**
   * Why a new call cannot start, given the live call that is in the way: this pair's own call (both called at
   * once), the caller's other call, or the other person's call with someone else (PEER_BUSY). In that last case
   * the other person never hears it ring, so their chat with the caller gets a "Missed call" line to call back
   * from (owner 2026-11-22); never for the walkie-talkie.
   */
  private busy(live: Call, userId: string, connectionId: string, kind: CallKind): AppError {
    if (live.connectionId === connectionId) return this.inProgress(live.id);
    if (live.callerUserId === userId || live.calleeUserId === userId) return this.inProgress("");
    if (kind === "video" || kind === "voice") {
      try {
        this.onMissed?.({ connectionId, callerUserId: userId, kind });
      } catch {
        // The chat line is best effort.
      }
    }
    return appError(409, "PEER_BUSY");
  }

  private liveCallFor(connectionId: string) {
    return this.prisma.call.findFirst({ where: { connectionId, status: { in: [...LIVE] } } });
  }

  /** The app then fetches GET /calls/current to show the existing call. */
  private inProgress(_callId: string): AppError {
    return appError(409, "CALL_IN_PROGRESS");
  }

  private requireMedia(): MediaGateway {
    if (!this.media) throw appError(503, "MEDIA_UNAVAILABLE");
    return this.media;
  }

  private view(call: Call & { caller: { id: string; username: string }; callee: { id: string; username: string } }, userId: string): CallView {
    const isCaller = call.callerUserId === userId;
    const peer = isCaller ? call.callee : call.caller;
    return {
      id: call.id,
      kind: call.kind as CallKind,
      status: call.status,
      role: isCaller ? "caller" : "callee",
      peer: { id: peer.id, username: peer.username },
      createdAt: call.createdAt,
      acceptedAt: call.acceptedAt,
      endedAt: call.endedAt,
      endReason: call.endReason,
    };
  }
}
