import type { MediaGateway } from "../calls/media.js";
import type { PrismaClient } from "../generated/prisma/client.js";
import { audit } from "../auth/audit.js";
import { normalizeUsername } from "../auth/service.js";
import { AppError, appError } from "../errors.js";
import type { GameService } from "../games/service.js";
import type { PushService } from "../push/service.js";
import type { RealtimeHub } from "../realtime/hub.js";
import type { SnapService } from "../snaps/service.js";

const LIVE_CALLS = ["ringing", "accepted", "active"];
const PUSH_TTL_SECONDS = 7 * 24 * 60 * 60;

export interface DeletionParts {
  hub?: Pick<RealtimeHub, "publish" | "disconnect"> | null;
  snaps?: Pick<SnapService, "removeFiles"> | null;
  games?: Pick<GameService, "dropUser"> | null;
  media?: Pick<MediaGateway, "deleteRoom"> | null;
  push?: Pick<PushService, "notifyUser"> | null;
}

/**
 * Deletes a user for good (D-41, owner 2026-12-23): the account and everything of theirs, and, for the people they were
 * connected with, the connection with its chat, calls, snaps and celebration photos. The database part is one function
 * (`delete_app_user`), because the running backend may not delete connections. Older backups hold the data until they
 * age out (docs/16).
 */
export class UserDeletion {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly parts: DeletionParts = {},
  ) {}

  /** [typedUsername] must be the user's own, so nobody is deleted by a wrong tap. */
  async delete(userId: string, typedUsername: string, adminId: string | null): Promise<void> {
    const { hub, snaps, games, media, push } = this.parts;
    const user = await this.prisma.user.findUnique({ where: { id: userId }, select: { username: true } });
    if (!user) throw appError(404, "NOT_FOUND");
    if (normalizeUsername(typedUsername) !== user.username) throw new AppError(400, "VALIDATION_FAILED", "That is not this user's username. Nothing was deleted.");

    // What lives outside the database, or on other phones, is read first.
    const mine = { connection: { OR: [{ userAId: userId }, { userBId: userId }] } };
    const connections = await this.prisma.connection.findMany({ where: mine.connection, select: { id: true, userAId: true, userBId: true } });
    const peers = connections.map((c) => (c.userAId === userId ? c.userBId : c.userAId));
    const given = await this.prisma.user.findMany({
      where: { OR: [{ medicines: { some: { setById: userId } } }, { givenWaterPlans: { some: { setById: userId } } }] },
      select: { id: true },
    });

    const [calls, files] = await this.prisma.$transaction(async (tx) => {
      const live = await tx.call.findMany({ where: { ...mine, status: { in: LIVE_CALLS } }, select: { id: true, livekitRoom: true } });
      const waiting = await tx.snap.findMany({ where: mine, select: { id: true } });
      const [row] = await tx.$queryRaw<{ deleted: boolean }[]>`SELECT delete_app_user(${userId}::uuid) AS deleted`;
      if (!row?.deleted) throw appError(404, "NOT_FOUND");
      await audit(tx, { actorType: "admin", actorId: adminId, action: "admin.user_deleted", targetType: "user", targetId: userId });
      return [live, waiting.map((s) => s.id)] as const;
    });

    // The user is gone; the rest is tidying up, and one failure must not stop the others.
    games?.dropUser(userId);
    hub?.disconnect(userId);
    await snaps?.removeFiles(files);
    for (const call of calls) {
      await media?.deleteRoom(call.livekitRoom).catch(() => undefined);
      hub?.publish(peers, { type: "call.changed", callId: call.id });
    }
    for (const c of connections) hub?.publish(peers, { type: "connection.changed", requestId: c.id });
    hub?.publish(peers, { type: "notes.changed", noteId: userId });
    hub?.publish(peers, { type: "wellness.changed" });
    hub?.publish(peers, { type: "finance.changed" });
    // A medicine the deleted user had set would ring on until that phone reads the reminders again (D-40).
    for (const p of given) void push?.notifyUser(p.id, { t: "wellness" }, { highPriority: true, ttlSeconds: PUSH_TTL_SECONDS }).catch(() => undefined);
  }
}
