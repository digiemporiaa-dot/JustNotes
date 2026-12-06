import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { ARROWS, GAME_KINDS, type ArrowKind, type ArrowPart, type GameKind, type GameService } from "../games/service.js";

const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
const MINUTE = 60_000;
const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id: { type: "string", pattern: UUID } } } as const;
const emptyBody = { type: "object", additionalProperties: false, properties: {} } as const;

const gameSchema = {
  type: "object",
  additionalProperties: false,
  required: ["id", "connectionId", "kind", "state", "invitedByYou", "seed", "yourHp", "peerHp", "yourLives", "peerLives", "yourArrows", "peerArrows", "peerUsername", "winner", "endReason", "treat", "startsAt", "endsAt"],
  properties: {
    id: { type: "string" },
    connectionId: { type: "string" },
    kind: { type: "string", enum: GAME_KINDS },
    state: { type: "string", enum: ["invited", "playing", "over"] },
    invitedByYou: { type: "boolean" },
    seed: { type: "integer" },
    yourHp: { type: "integer" },
    peerHp: { type: "integer" },
    yourLives: { type: "integer" },
    peerLives: { type: "integer" },
    yourArrows: { type: "integer" },
    peerArrows: { type: "integer" },
    peerUsername: { type: "string" },
    winner: { type: ["string", "null"], enum: ["you", "peer", null] },
    endReason: { type: ["string", "null"], enum: ["won", "arrows", "time", "left", "declined", "cancelled", "expired", "idle", null] },
    treat: { type: ["string", "null"], enum: ["party", "date", "gift", "empty", null] },
    startsAt: { type: ["string", "null"] },
    endsAt: { type: ["string", "null"] },
  },
} as const;

export interface GameRouteOptions {
  auth: AuthService;
  games: GameService;
}

/**
 * The games (D-33, docs/14-api-contracts.md §13): Arrow Duel and Jet Duel, live between two paired people; nothing is
 * stored. Inviting, accepting and leaving are HTTP; Arrow Duel's shots and hits too, while Jet Duel's movement, shots
 * and hits travel over the WebSocket (§10).
 */
export async function gameRoutes(app: FastifyInstance, opts: GameRouteOptions) {
  const { auth, games } = opts;
  const user = requireUser(auth);

  app.get(
    "/games",
    {
      onRequest: user,
      config: { rateLimit: { max: 60, timeWindow: MINUTE } },
      schema: { response: { 200: { type: "object", additionalProperties: false, required: ["games"], properties: { games: { type: "array", items: gameSchema } } } } },
    },
    async (request) => ({ games: games.mine(authOf(request).user.id) }),
  );

  app.get<{ Params: { id: string } }>(
    "/connections/:id/game",
    {
      onRequest: user,
      config: { rateLimit: { max: 120, timeWindow: MINUTE } },
      schema: { params: idParams, response: { 200: { type: "object", additionalProperties: false, required: ["game"], properties: { game: { anyOf: [gameSchema, { type: "null" }] } } } } },
    },
    async (request) => ({ game: await games.current(authOf(request).user.id, request.params.id) }),
  );

  app.post<{ Params: { id: string }; Body: { kind?: GameKind } }>(
    "/connections/:id/game",
    {
      onRequest: user,
      bodyLimit: 1_024,
      config: { rateLimit: { max: 10, timeWindow: MINUTE } },
      schema: {
        params: idParams,
        // Without a kind (the app of 2026-12-05, which knew only Jet Duel), Jet Duel.
        body: { type: "object", additionalProperties: false, properties: { kind: { type: "string", enum: GAME_KINDS } } },
        response: { 201: gameSchema },
      },
    },
    async (request, reply) => reply.status(201).send(await games.invite(authOf(request).user.id, request.params.id, request.body?.kind ?? "jet")),
  );

  app.post<{ Params: { id: string } }>(
    "/games/:id/accept",
    {
      onRequest: user,
      bodyLimit: 1_024,
      config: { rateLimit: { max: 20, timeWindow: MINUTE } },
      schema: { params: idParams, body: emptyBody, response: { 200: gameSchema } },
    },
    async (request) => games.accept(authOf(request).user.id, request.params.id),
  );

  app.post<{ Params: { id: string } }>(
    "/games/:id/leave",
    {
      onRequest: user,
      bodyLimit: 1_024,
      config: { rateLimit: { max: 20, timeWindow: MINUTE } },
      schema: { params: idParams, body: emptyBody, response: { 200: gameSchema } },
    },
    async (request) => games.leave(authOf(request).user.id, request.params.id),
  );

  app.post<{ Params: { id: string }; Body: { seq: number; vx: number; vy: number; kind?: ArrowKind; x?: number; y?: number } }>(
    "/games/:id/shots",
    {
      onRequest: user,
      bodyLimit: 1_024,
      // At most about one shot a second is allowed by the game itself.
      config: { rateLimit: { max: 90, timeWindow: MINUTE } },
      schema: {
        params: idParams,
        body: {
          type: "object",
          additionalProperties: false,
          required: ["seq", "vx", "vy"],
          properties: {
            seq: { type: "integer", minimum: 1, maximum: 1_000_000 },
            vx: { type: "number", minimum: -60, maximum: 60 },
            vy: { type: "number", minimum: -60, maximum: 60 },
            kind: { type: "string", enum: Object.keys(ARROWS) },
            // Where the arrow left the bow (archers move since 2026-12-06); both or neither.
            x: { type: "number", minimum: -10, maximum: 60 },
            y: { type: "number", minimum: -10, maximum: 30 },
          },
        },
        response: { 204: { type: "null" } },
      },
    },
    async (request, reply) => {
      await games.arrowShot(authOf(request).user.id, request.params.id, request.body);
      return reply.status(204).send();
    },
  );

  app.post<{ Params: { id: string }; Body: { seq: number; part: ArrowPart; by?: "peer" } }>(
    "/games/:id/hits",
    {
      onRequest: user,
      bodyLimit: 1_024,
      config: { rateLimit: { max: 90, timeWindow: MINUTE } },
      schema: {
        params: idParams,
        body: {
          type: "object",
          additionalProperties: false,
          required: ["seq", "part"],
          properties: {
            seq: { type: "integer", minimum: 1, maximum: 1_000_000 },
            part: { type: "string", enum: ["head", "body", "legs", "splash", "miss"] },
            // "peer": the caller was the target of the other archer's arrow [seq] (since 2026-12-06).
            by: { type: "string", enum: ["peer"] },
          },
        },
        response: { 200: gameSchema },
      },
    },
    async (request) => games.arrowHit(authOf(request).user.id, request.params.id, request.body),
  );
}
