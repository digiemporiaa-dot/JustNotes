import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { appError } from "../errors.js";
import { TREAT_PHOTO_MAX, type TreatService, type TreatView } from "../treats/service.js";

const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
const MINUTE = 60_000;
const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id: { type: "string", pattern: UUID } } } as const;
const emptyBody = { type: "object", additionalProperties: false, properties: {} } as const;

const bucket = { type: "object", additionalProperties: false, required: ["done", "total"], properties: { done: { type: "integer" }, total: { type: "integer" } } } as const;
const treatSchema = {
  type: "object",
  additionalProperties: false,
  required: ["id", "kind", "owedByYou", "status", "hasPhoto", "createdAt", "submittedAt", "doneAt"],
  properties: {
    id: { type: "string" },
    kind: { type: "string", enum: ["party", "date", "gift"] },
    owedByYou: { type: "boolean" },
    status: { type: "string", enum: ["owed", "submitted", "done"] },
    hasPhoto: { type: "boolean" },
    createdAt: { type: "string", format: "date-time" },
    submittedAt: { type: ["string", "null"], format: "date-time" },
    doneAt: { type: ["string", "null"], format: "date-time" },
  },
} as const;

const toJson = (t: TreatView) => ({
  ...t,
  createdAt: t.createdAt.toISOString(),
  submittedAt: t.submittedAt?.toISOString() ?? null,
  doneAt: t.doneAt?.toISOString() ?? null,
});

/** Party, Date and Gift buckets after Arrow Duel (D-34, docs/14-api-contracts.md §14). Photo bytes are never logged. */
export async function treatRoutes(app: FastifyInstance, opts: { auth: AuthService; treats: TreatService }) {
  const { treats } = opts;
  const user = requireUser(opts.auth);

  app.addContentTypeParser("image/jpeg", { parseAs: "buffer", bodyLimit: TREAT_PHOTO_MAX }, (_request, body, done) => done(null, body));

  app.get<{ Params: { id: string } }>(
    "/connections/:id/treats",
    {
      onRequest: user,
      config: { rateLimit: { max: 120, timeWindow: MINUTE } },
      schema: {
        params: idParams,
        response: {
          200: {
            type: "object",
            additionalProperties: false,
            required: ["counts", "items"],
            properties: {
              counts: { type: "object", additionalProperties: false, required: ["party", "date", "gift"], properties: { party: bucket, date: bucket, gift: bucket } },
              items: { type: "array", items: treatSchema },
            },
          },
        },
      },
    },
    async (request) => {
      const { counts, items } = await treats.list(authOf(request).user.id, request.params.id);
      return { counts, items: items.map(toJson) };
    },
  );

  app.post<{ Params: { id: string } }>(
    "/treats/:id/photo",
    {
      onRequest: user,
      bodyLimit: TREAT_PHOTO_MAX,
      config: { rateLimit: { max: 10, timeWindow: MINUTE } },
      schema: { params: idParams, response: { 200: treatSchema } },
    },
    async (request) => {
      if (request.headers["content-type"] !== "image/jpeg" || !Buffer.isBuffer(request.body)) throw appError(415, "UNSUPPORTED_MEDIA_TYPE");
      return toJson(await treats.submit(authOf(request).user.id, request.params.id, request.body));
    },
  );

  for (const [path, decide] of [
    ["/treats/:id/approve", (u: string, id: string) => treats.approve(u, id)],
    ["/treats/:id/reject", (u: string, id: string) => treats.reject(u, id)],
  ] as const) {
    app.post<{ Params: { id: string } }>(
      path,
      {
        onRequest: user,
        bodyLimit: 1_024,
        config: { rateLimit: { max: 30, timeWindow: MINUTE } },
        schema: { params: idParams, body: emptyBody, response: { 200: treatSchema } },
      },
      async (request) => toJson(await decide(authOf(request).user.id, request.params.id)),
    );
  }

  app.get<{ Params: { id: string } }>(
    "/treats/:id/photo",
    { onRequest: user, config: { rateLimit: { max: 120, timeWindow: MINUTE } }, schema: { params: idParams } },
    async (request, reply) => {
      const photo = await treats.photo(authOf(request).user.id, request.params.id);
      return reply.header("content-type", "image/jpeg").header("cache-control", "private, no-store").send(photo);
    },
  );
}
