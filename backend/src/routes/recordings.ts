import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import type { RecordingService } from "../recordings/service.js";
import { idParams } from "./schemas.js";

/**
 * Call recording control (D-33, provisional, server-side egress). A participant starts/stops recording the
 * audio of a call they are in; the app shows both people a "Recording" banner, so this is consented.
 */
export async function recordingRoutes(app: FastifyInstance, opts: { auth: AuthService; recordings: RecordingService }) {
  const { recordings } = opts;
  const user = requireUser(opts.auth);
  const MINUTE = 60_000;

  app.post<{ Params: { id: string } }>(
    "/calls/:id/recording/start",
    {
      onRequest: user,
      config: { rateLimit: { max: 30, timeWindow: MINUTE } },
      schema: { params: idParams, body: { type: "object", additionalProperties: false, properties: {} }, response: { 200: { type: "object", additionalProperties: false, required: ["id"], properties: { id: { type: "string" } } } } },
    },
    async (request) => recordings.start(authOf(request).user.id, request.params.id),
  );

  app.post<{ Params: { id: string } }>(
    "/calls/:id/recording/stop",
    {
      onRequest: user,
      config: { rateLimit: { max: 30, timeWindow: MINUTE } },
      schema: { params: idParams, body: { type: "object", additionalProperties: false, properties: {} }, response: { 200: { type: "object", additionalProperties: false, properties: {} } } },
    },
    async (request, reply) => {
      await recordings.stop(authOf(request).user.id, request.params.id);
      return reply.status(200).send({});
    },
  );
}
