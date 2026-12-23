import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { AMOUNT_MAX, FINANCE_NOTE_MAX, type EntryInput, type FinanceService } from "../finance/service.js";

const id = { type: "string", pattern: "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$" } as const;
const month = { type: "string", pattern: "^\\d{4}-\\d{2}$" } as const;
const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id } } as const;
const monthParams = { type: "object", required: ["month"], additionalProperties: false, properties: { month } } as const;
const amount = { type: "integer", minimum: 1, maximum: AMOUNT_MAX } as const;
const entry = {
  day: { type: "string", pattern: "^\\d{4}-\\d{2}-\\d{2}$" },
  kind: { type: "string", enum: ["income", "expense", "saving"] },
  amount,
  category: { type: "string", pattern: "^[a-z]{2,20}$" },
  note: { type: "string", maxLength: FINANCE_NOTE_MAX },
} as const;
const entryKeys = ["day", "kind", "amount", "category", "note"] as const;

const object = <P extends Record<string, unknown>>(properties: P) => ({ type: "object", additionalProperties: false, required: Object.keys(properties), properties }) as const;
const orNull = (schema: Record<string, unknown>) => ({ anyOf: [schema, { type: "null" }] });
const integer = { type: "integer" } as const;
const text = { type: "string" } as const;

const response = object({
  ai: orNull(object({ company: text, left: integer })),
  people: {
    type: "array",
    items: object({
      mine: { type: "boolean" },
      username: text,
      nickname: { type: ["string", "null"] },
      avatar: { type: ["string", "null"] },
      goal: { type: ["integer", "null"] },
      score: orNull(object({ total: integer, saving: integer, goal: integer, better: { type: ["integer", "null"] } })),
      opening: integer,
      history: { type: "array", items: object({ month: text, income: integer, expense: integer, putAside: integer }) },
      entries: { type: "array", items: object({ id: text, day: text, kind: text, amount: integer, category: text, note: text }) },
      tips: orNull(object({ summary: text, tips: { type: "array", items: object({ title: text, detail: text, saves: integer }) }, at: text })),
    }),
  },
});

/** Monthly finance with AI tips (D-39, docs/14-api-contracts.md §finance). Amounts and notes are never logged. */
export async function financeRoutes(app: FastifyInstance, opts: { auth: AuthService; finance: FinanceService }) {
  const { finance } = opts;
  const user = requireUser(opts.auth);
  const config = { rateLimit: { max: 120, timeWindow: 60_000 } };

  app.get<{ Params: { month: string } }>("/finance/:month", { onRequest: user, schema: { params: monthParams, response: { 200: response } } }, async (request) =>
    finance.list(authOf(request).user.id, request.params.month),
  );

  app.put<{ Params: { id: string }; Body: EntryInput }>(
    "/finance/entries/:id",
    { onRequest: user, config, schema: { params: idParams, body: { type: "object", additionalProperties: false, required: entryKeys, properties: entry } } },
    async (request, reply) => {
      await finance.save(authOf(request).user.id, request.params.id, request.body);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { id: string } }>("/finance/entries/:id", { onRequest: user, config, schema: { params: idParams } }, async (request, reply) => {
    await finance.remove(authOf(request).user.id, request.params.id);
    return reply.code(204).send();
  });

  app.put<{ Body: { goal: number | null } }>(
    "/finance/goal",
    { onRequest: user, config, schema: { body: { type: "object", additionalProperties: false, required: ["goal"], properties: { goal: { type: ["integer", "null"], minimum: 1, maximum: AMOUNT_MAX } } } } },
    async (request, reply) => {
      await finance.setGoal(authOf(request).user.id, request.body.goal);
      return reply.code(204).send();
    },
  );

  // The answer takes some seconds; the app then reads the month again.
  app.post<{ Params: { month: string } }>(
    "/finance/:month/tips",
    { onRequest: user, config: { rateLimit: { max: 10, timeWindow: 60_000 } }, schema: { params: monthParams } },
    async (request, reply) => {
      await finance.askTips(authOf(request).user.id, request.params.month);
      return reply.code(204).send();
    },
  );
}
