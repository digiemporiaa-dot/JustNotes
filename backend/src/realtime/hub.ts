import type { WebSocket } from "ws";
import type { EventPublisher, RealtimeEvent } from "./events.js";

/** Open app sockets per user (a single backend instance, docs/02 ADR-07: no cross-node fan-out). */
export class RealtimeHub implements EventPublisher {
  private readonly byUser = new Map<string, Set<WebSocket>>();

  add(userId: string, socket: WebSocket) {
    let set = this.byUser.get(userId);
    if (!set) this.byUser.set(userId, (set = new Set()));
    set.add(socket);
  }

  remove(userId: string, socket: WebSocket) {
    const set = this.byUser.get(userId);
    if (!set) return;
    set.delete(socket);
    if (set.size === 0) this.byUser.delete(userId);
  }

  /** Closes the user's sockets: their account is gone, the app signs out (4403, see routes/realtime.ts). */
  disconnect(userId: string) {
    for (const socket of [...(this.byUser.get(userId) ?? [])]) socket.close(4403, "session ended");
  }

  connected(userId: string): number {
    return this.byUser.get(userId)?.size ?? 0;
  }

  /** Open sockets across all users (Admin Console health). */
  total(): number {
    let n = 0;
    for (const set of this.byUser.values()) n += set.size;
    return n;
  }

  publish(userIds: readonly string[], event: RealtimeEvent) {
    const { type, ...data } = event;
    const frame = JSON.stringify({ type, data });
    for (const id of new Set(userIds)) {
      for (const socket of this.byUser.get(id) ?? []) {
        if (socket.readyState === socket.OPEN) socket.send(frame);
      }
    }
  }
}
