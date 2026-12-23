/**
 * Live "something changed" signals to the apps (docs/14-api-contracts.md §10). They carry IDs only:
 * the app fetches the details over the REST API, so every rule (authorization, epochs, deletion)
 * stays in one place and no message text travels over the socket.
 */
export type RealtimeEvent =
  | { type: "chat.changed"; conversationId: string }
  /** The other person is typing right now (sent to them only; nothing is stored). */
  | { type: "chat.typing"; conversationId: string }
  | { type: "call.changed"; callId: string }
  /** A snap was sent to or opened by this user in this connection (D-27). */
  | { type: "snap.changed"; connectionId: string }
  | { type: "connection.changed"; requestId: string }
  /** A note was written, changed, deleted or got a line (owner 2026-11-26: live notes). To its writer and their connections. */
  | { type: "notes.changed"; noteId: string }
  /** Water or medicine reminders (D-37) of this user or someone they are connected with changed. */
  | { type: "wellness.changed" }
  | { type: "finance.changed" }
  /** Arrow Duel (D-33): a game on this connection was offered, accepted, declined, left or finished. */
  | { type: "game.changed"; connectionId: string }
  /** Party/Date/Gift buckets (D-34): something was owed, a photo sent, approved or rejected on this connection. */
  | { type: "treat.changed"; connectionId: string }
  /**
   * Arrow Duel: the other archer's shot, to the opponent only. The game signals carry values instead of IDs: a game
   * needs them within a fraction of a second, and they are numbers only (no text, nothing stored).
   */
  | { type: "game.shot"; gameId: string; seq: number; vx: number; vy: number; kind: string; x?: number; y?: number }
  /** The other player's movement and aim, to the opponent only (Jet Duel; Arrow Duel since 2026-12-06). */
  | { type: "game.move"; gameId: string; x: number; y: number; vx: number; vy: number; aim: number; f: number }
  /** Jet Duel: the other player fired a [weapon] from (x, y) at [angle] radians. */
  | { type: "game.fire"; gameId: string; seq: number; x: number; y: number; angle: number; weapon: string }
  /**
   * Shot [seq] hit [target] ("you": this user was hit; "peer": this user's shot hit the other person) in [part]; [hp]
   * and [lives] are what the hit player has left. Arrow Duel: to the hit archer only, with the arrow [kind] and
   * [weapon] "bow". Jet Duel: to both, with the gun as [weapon] ([kind] "normal").
   */
  | { type: "game.hit"; gameId: string; seq: number; part: string; hp: number; lives: number; weapon: string; kind: string; target: "you" | "peer" };

export interface EventPublisher {
  /** Best effort and immediate: users without an open socket simply miss it (they poll or get a push). */
  publish(userIds: readonly string[], event: RealtimeEvent): void;
}
