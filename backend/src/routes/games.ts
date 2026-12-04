import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { ARROWS, type ArrowKind, type GameService, type HitPart } from "../games/service.js";

const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
const MINUTE = 60_000;
const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id: { type: "string", pattern: UUID } } } as const;
const emptyBody = { type: "object", additionalProperties: false, properties: {} } as const;

const gameSchema = {
  type: "object",
  additionalProperties: false,
  required: ["id", "connectionId", "state", "invitedByYou", "seed", "yourHp", "peerHp", "yourLives", "peerLives", "yourArrows", "peerArrows", "peerUsername", "winner", "endReason", "treat", "startsAt"],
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
    yourArrows: { type: "integer" },
    peerArrows: { type: "integer" },
    peerUsername: { type: "string" },
    winner: { type: ["string", "null"], enum: ["you", "peer", null] },
    endReason: { type: ["string", "null"], enum: ["won", "arrows", "left", "declined", "cancelled", "expired", "idle", null] },
    treat: { type: ["string", "null"], enum: ["party", "date", "gift", "empty", null] },
    startsAt: { type: ["string", "null"] },
  },
} as const;

export interface GameRouteOptions {
  auth: AuthService;
  games: GameService;
}

/** Arrow Duel (D-33, docs/14-api-contracts.md §13): live archery between two paired people; nothing is stored. */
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

  app.post<{ Params: { id: string }; Body: { seq: number; vx: number; vy: number; kind?: ArrowKind } }>(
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
          },
        },
        response: { 204: { type: "null" } },
      },
    },
    async (request, reply) => {
      await games.shot(authOf(request).user.id, request.params.id, request.body);
      return reply.status(204).send();
    },
  );

  app.post<{ Params: { id: string }; Body: { seq: number; part: HitPart } }>(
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
          },
        },
        response: { 200: gameSchema },
      },
    },
    async (request) => games.hit(authOf(request).user.id, request.params.id, request.body),
  );
}
