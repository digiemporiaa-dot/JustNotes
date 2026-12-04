import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { EventPublisher } from "../realtime/events.js";
import type { PushService } from "../push/service.js";

/**
 * Party, Date and Gift buckets (owner 2026-12-04, D-34). Each Arrow Duel with a winner puts one of them, picked at
 * random, into the pair's bucket of that name: the loser owes it to the winner. The loser fulfils it with a photo
 * taken with the camera; the winner approves it (done, the photo is kept for good) or rejects it (the photo is
 * deleted and it is owed again).
 */
export const TREAT_KINDS = ["party", "date", "gift"] as const;
export type TreatKind = (typeof TREAT_KINDS)[number];
export type TreatStatus = "owed" | "submitted" | "done";

/** The largest photo taken, in bytes (the app sends about 1600 px JPEGs, well under this). */
export const TREAT_PHOTO_MAX = 2 * 1024 * 1024;

export interface TreatView {
  id: string;
  kind: TreatKind;
  /** True when the caller lost and owes it; false when the caller won it. */
  owedByYou: boolean;
  status: TreatStatus;
  hasPhoto: boolean;
  createdAt: Date;
  submittedAt: Date | null;
  doneAt: Date | null;
}

/** Per bucket: how many were fulfilled and how many there are in all. */
export type TreatCounts = Record<TreatKind, { done: number; total: number }>;

export function emptyCounts(): TreatCounts {
  return { party: { done: 0, total: 0 }, date: { done: 0, total: 0 }, gift: { done: 0, total: 0 } };
}

const VIEW_SELECT = { id: true, kind: true, winnerId: true, loserId: true, status: true, createdAt: true, submittedAt: true, doneAt: true, connectionId: true } as const;

type Row = { id: string; kind: string; winnerId: string; loserId: string; status: string; createdAt: Date; submittedAt: Date | null; doneAt: Date | null; connectionId: string };

export class TreatService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly events: EventPublisher | null = null,
    private readonly push: PushService | null = null,
  ) {}

  /** A duel was won: [kind] goes into the pair's bucket, owed by [loserId]. */
  async award(connectionId: string, winnerId: string, loserId: string, kind: TreatKind): Promise<void> {
    await this.prisma.duelTreat.create({ data: { connectionId, winnerId, loserId, kind } });
    this.changed(connectionId, [winnerId, loserId]);
  }

  /** The pair's buckets, newest first, for one of the two people on the connection. */
  async list(userId: string, connectionId: string): Promise<{ counts: TreatCounts; items: TreatView[] }> {
    await this.requireMember(userId, connectionId);
    const rows = await this.prisma.duelTreat.findMany({ where: { connectionId }, select: VIEW_SELECT, orderBy: { createdAt: "desc" } });
    const counts = emptyCounts();
    for (const r of rows) {
      const c = counts[r.kind as TreatKind];
      c.total += 1;
      if (r.status === "done") c.done += 1;
    }
    return { counts, items: rows.map((r) => this.view(r, userId)) };
  }

  /** Bucket counts for each of [connectionIds] (the chat list). */
  async counts(connectionIds: readonly string[]): Promise<Map<string, TreatCounts>> {
    const out = new Map<string, TreatCounts>();
    if (connectionIds.length === 0) return out;
    const groups = await this.prisma.duelTreat.groupBy({
      by: ["connectionId", "kind", "status"],
      where: { connectionId: { in: [...connectionIds] } },
      _count: { _all: true },
    });
    for (const g of groups) {
      const counts = out.get(g.connectionId) ?? emptyCounts();
      const c = counts[g.kind as TreatKind];
      c.total += g._count._all;
      if (g.status === "done") c.done += g._count._all;
      out.set(g.connectionId, counts);
    }
    return out;
  }

  /** The loser sends the celebration photo (a JPEG); the winner is asked to approve it. */
  async submit(userId: string, treatId: string, photo: Buffer): Promise<TreatView> {
    const row = await this.find(userId, treatId);
    if (row.loserId !== userId || row.status !== "owed") throw appError(409, "CONFLICT");
    if (photo.length === 0 || photo.length > TREAT_PHOTO_MAX) throw appError(413, "PAYLOAD_TOO_LARGE");
    if (photo[0] !== 0xff || photo[1] !== 0xd8 || photo[2] !== 0xff) throw appError(415, "UNSUPPORTED_MEDIA_TYPE");
    const updated = await this.prisma.duelTreat.update({
      where: { id: treatId, status: "owed" },
      data: { status: "submitted", photo: new Uint8Array(photo), submittedAt: new Date() },
      select: VIEW_SELECT,
    });
    this.changed(row.connectionId, [row.winnerId, row.loserId]);
    // Content-free, like every push (docs/10): shown as "New notes added".
    void this.push?.notifyUser(row.winnerId, { t: "msg" }, { highPriority: false, ttlSeconds: 3600 }).catch(() => undefined);
    return this.view(updated, userId);
  }

  /** The winner approves the photo: the treat is done and the photo stays. */
  async approve(userId: string, treatId: string): Promise<TreatView> {
    return this.decide(userId, treatId, true);
  }

  /** The winner rejects the photo: it is deleted and the treat is owed again. */
  async reject(userId: string, treatId: string): Promise<TreatView> {
    return this.decide(userId, treatId, false);
  }

  /** The photo, for either of the two people. */
  async photo(userId: string, treatId: string): Promise<Buffer> {
    const row = await this.find(userId, treatId);
    const withPhoto = await this.prisma.duelTreat.findUnique({ where: { id: row.id }, select: { photo: true } });
    if (!withPhoto?.photo) throw appError(404, "NOT_FOUND");
    return Buffer.from(withPhoto.photo);
  }

  private async decide(userId: string, treatId: string, approve: boolean): Promise<TreatView> {
    const row = await this.find(userId, treatId);
    if (row.winnerId !== userId || row.status !== "submitted") throw appError(409, "CONFLICT");
    const updated = await this.prisma.duelTreat.update({
      where: { id: treatId, status: "submitted" },
      data: approve ? { status: "done", doneAt: new Date() } : { status: "owed", photo: null, submittedAt: null },
      select: VIEW_SELECT,
    });
    this.changed(row.connectionId, [row.winnerId, row.loserId]);
    void this.push?.notifyUser(row.loserId, { t: "msg" }, { highPriority: false, ttlSeconds: 3600 }).catch(() => undefined);
    return this.view(updated, userId);
  }

  private async find(userId: string, treatId: string): Promise<Row> {
    const row = await this.prisma.duelTreat.findUnique({ where: { id: treatId }, select: VIEW_SELECT });
    if (!row || (row.winnerId !== userId && row.loserId !== userId)) throw appError(404, "NOT_FOUND");
    return row;
  }

  private async requireMember(userId: string, connectionId: string) {
    const c = await this.prisma.connection.findFirst({ where: { id: connectionId, OR: [{ userAId: userId }, { userBId: userId }] }, select: { id: true } });
    if (!c) throw appError(404, "NOT_FOUND");
  }

  private changed(connectionId: string, userIds: readonly string[]) {
    this.events?.publish(userIds, { type: "treat.changed", connectionId });
  }

  private view(r: Row, userId: string): TreatView {
    return {
      id: r.id,
      kind: r.kind as TreatKind,
      owedByYou: r.loserId === userId,
      status: r.status as TreatStatus,
      hasPhoto: r.status !== "owed",
      createdAt: r.createdAt,
      submittedAt: r.submittedAt,
      doneAt: r.doneAt,
    };
  }
}
