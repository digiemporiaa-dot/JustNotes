import type { PrismaClient } from "../generated/prisma/client.js";

/** The user and the people they are connected with. */
export interface ConnectedPeople {
  /** The user first, then everyone they are connected with. */
  ids: string[];
  /** The user's own names for them (D-32); people without one are left out. */
  nicknames: Map<string, string>;
}

/**
 * Who a user may see and who may see them: notes (D-31), reminders (D-37) and finance (D-39) all follow this one rule.
 * Widening it is the owner's decision.
 */
export async function connectedPeople(prisma: PrismaClient, userId: string): Promise<ConnectedPeople> {
  const connections = await prisma.connection.findMany({
    where: { OR: [{ userAId: userId }, { userBId: userId }] },
    select: { userAId: true, userBId: true, nicknames: { where: { userId }, select: { nickname: true } } },
  });
  const ids = [userId];
  const nicknames = new Map<string, string>();
  for (const c of connections) {
    const peer = c.userAId === userId ? c.userBId : c.userAId;
    ids.push(peer);
    const nickname = c.nicknames[0]?.nickname;
    if (nickname) nicknames.set(peer, nickname);
  }
  return { ids, nicknames };
}
