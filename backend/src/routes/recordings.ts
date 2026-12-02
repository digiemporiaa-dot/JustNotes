import type { Readable } from "node:stream";
import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import type { RecordingService } from "../recordings/service.js";
import { appError } from "../errors.js";
import { idParams } from "./schemas.js";

/**
 * Call recording upload (D-33, provisional). A participant streams the audio of a call they were in; the app
 * shows both people a "Recording" banner, so this is consented. The bytes are never logged.
 */
export async function recordingRoutes(app: FastifyInstance, opts: { auth: AuthService; recordings: RecordingService }) {
  const { recordings } = opts;
  const user = requireUser(opts.auth);
  const MINUTE = 60_000;

  app.addContentTypeParser(["audio/mp4", "audio/aac", "audio/m4a"], (_request, payload, done) => done(null, payload));

  app.post<{ Params: { id: string }; Querystring: { durationSec?: number } }>(
    "/calls/:id/recording",
    {
      onRequest: user,
      config: { rateLimit: { max: 20, timeWindow: MINUTE } },
      schema: {
        params: idParams,
        querystring: {
          type: "object",
          additionalProperties: false,
          properties: { durationSec: { type: "integer", minimum: 0, maximum: 86_400 } },
        },
        response: { 201: { type: "object", additionalProperties: false, required: ["id"], properties: { id: { type: "string" } } } },
      },
    },
    async (request, reply) => {
      const ct = request.headers["content-type"] ?? "";
      if (!ct.startsWith("audio/")) throw appError(415, "UNSUPPORTED_MEDIA_TYPE");
      const stored = await recordings.store(authOf(request).user.id, request.params.id, request.body as Readable, request.query.durationSec ?? null);
      return reply.status(201).send(stored);
    },
  );
}
