import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import type { GameService } from "../games/service.js";

const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
const MINUTE = 60_000;
const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id: { type: "string", pattern: UUID } } } as const;
const emptyBody = { type: "object", additionalProperties: false, properties: {} } as const;

const gameSchema = {
  type: "object",
  additionalProperties: false,
  required: ["id", "connectionId", "state", "invitedByYou", "seed", "yourHp", "peerHp", "yourLives", "peerLives", "peerUsername", "winner", "endReason", "treat", "startsAt", "endsAt"],
  properties: {
    id: { type: "string" },
    connectionId: { type: "string" },
    state: { type: "string", enum: ["invited", "playing", "over"] },
    invitedByYou: { type: "boolean" },
    seed: { type: "integer" },
    yourHp: { type: "integer" },
    peerHp: { type: "integer" },
    yourLives: { type: "integer" },
    peerLives: { type: "integer" },
    peerUsername: { type: "string" },
    winner: { type: ["string", "null"], enum: ["you", "peer", null] },
    endReason: { type: ["string", "null"], enum: ["won", "time", "left", "declined", "cancelled", "expired", "idle", null] },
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
 * Arrow Duel (D-33, docs/14-api-contracts.md §13): a live jetpack gun duel between two paired people; nothing is
 * stored. Inviting, accepting and leaving are HTTP; movement, shots and hits travel over the WebSocket (§10).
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

  app.post<{ Params: { id: string } }>(
    "/connections/:id/game",
    {
      onRequest: user,
      bodyLimit: 1_024,
      config: { rateLimit: { max: 10, timeWindow: MINUTE } },
      schema: { params: idParams, body: emptyBody, response: { 201: gameSchema } },
    },
    async (request, reply) => reply.status(201).send(await games.invite(authOf(request).user.id, request.params.id)),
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
}
