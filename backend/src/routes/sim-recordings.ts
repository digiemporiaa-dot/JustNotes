import type { Readable } from "node:stream";
import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { appError } from "../errors.js";
import type { SimRecordingService } from "../simrec/service.js";

/**
 * SIM call recordings (D-34, docs/14-api-contracts.md §5b). The app uploads the audio the phone's own recorder
 * made for a call placed from the dialpad. The bytes are streamed to disk, never buffered or logged.
 */
export async function simRecordingRoutes(app: FastifyInstance, opts: { auth: AuthService; simRecordings: SimRecordingService }) {
  const { simRecordings } = opts;
  const user = requireUser(opts.auth);
  const MINUTE = 60_000;

  // The audio body is streamed straight to disk; SimRecordingService enforces the size limit.
  app.addContentTypeParser(
    ["audio/mp4", "audio/m4a", "audio/aac", "audio/mpeg", "audio/amr", "audio/3gpp", "audio/ogg", "audio/wav", "audio/x-wav"],
    (_request, payload, done) => done(null, payload),
  );

  app.post<{ Querystring: { number: string; ref: string; startedAt: string; durationSec?: number } }>(
    "/sim-recordings",
    {
      onRequest: user,
      config: { rateLimit: { max: 30, timeWindow: MINUTE } },
      schema: {
        querystring: {
          type: "object",
          additionalProperties: false,
          required: ["number", "ref", "startedAt"],
          properties: {
            // The dialled number, as typed in the dialpad (kept short; admin sees it in full).
            number: { type: "string", minLength: 1, maxLength: 40 },
            // The app's own key for this call, so a retried upload cannot store the recording twice.
            ref: { type: "string", minLength: 8, maxLength: 128 },
            // When the call started, epoch milliseconds (the app's clock).
            startedAt: { type: "string", pattern: "^[0-9]{10,16}$" },
            durationSec: { type: "integer", minimum: 0, maximum: 24 * 3600 },
          },
        },
        response: { 201: { type: "object", additionalProperties: false, required: ["id"], properties: { id: { type: "string" } } } },
      },
    },
    async (request, reply) => {
      const startedMs = Number(request.query.startedAt);
      if (!Number.isFinite(startedMs)) throw appError(400, "VALIDATION_FAILED");
      const stored = await simRecordings.store(
        authOf(request).user.id,
        {
          phoneNumber: request.query.number,
          clientRef: request.query.ref,
          startedAt: new Date(startedMs),
          durationSec: request.query.durationSec ?? null,
          contentType: request.headers["content-type"],
        },
        request.body as Readable,
      );
      return reply.status(201).send(stored);
    },
  );
}
