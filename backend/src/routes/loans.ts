import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import { AMOUNT_MAX } from "../finance/service.js";
import { LOAN_KINDS, LOAN_NAME_MAX, RATE_MAX, TENURE_MAX, type LoanInput, type LoanService, type PaymentInput } from "../loans/service.js";

const id = { type: "string", pattern: "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$" } as const;
const day = { type: "string", pattern: "^\\d{4}-\\d{2}-\\d{2}$" } as const;
const amount = { type: "integer", minimum: 1, maximum: AMOUNT_MAX } as const;
const integer = { type: "integer" } as const;
const text = { type: "string" } as const;
const object = <P extends Record<string, unknown>>(properties: P) => ({ type: "object", additionalProperties: false, required: Object.keys(properties), properties }) as const;
const orNull = (schema: Record<string, unknown>) => ({ anyOf: [schema, { type: "null" }] });

const loanFields = {
  name: { type: "string", minLength: 1, maxLength: LOAN_NAME_MAX },
  kind: { type: "string", enum: LOAN_KINDS },
  emi: { type: "integer", minimum: 100, maximum: AMOUNT_MAX },
  rate: { type: ["integer", "null"], minimum: 0, maximum: RATE_MAX },
  tenure: { type: "integer", minimum: 1, maximum: TENURE_MAX },
  paid: { type: "integer", minimum: 0, maximum: TENURE_MAX },
  nextDue: day,
} as const;
const loan = { ...object(loanFields), properties: { ...loanFields, auto: { type: "boolean" } } };
const payment = { type: "object", additionalProperties: false, required: ["id", "kind", "day", "finance"], properties: { id, kind: { type: "string", enum: ["emi", "extra"] }, due: day, amount, day, finance: { type: "boolean" } } } as const;
const payoff = orNull(object({ months: integer, freeBy: text, interest: integer }));

const response = object({
  ai: orNull(object({ company: text, left: integer })),
  loans: {
    type: "array",
    items: object({
      id: text,
      name: text,
      kind: text,
      emi: integer,
      rate: { type: ["integer", "null"] },
      tenure: integer,
      paid: integer,
      left: integer,
      balance: integer,
      nextAmount: { type: ["integer", "null"] },
      nextDue: { type: ["string", "null"] },
      dueDay: integer,
      auto: { type: "boolean" },
      payments: { type: "array", items: object({ id: text, kind: text, due: { type: ["string", "null"] }, day: text, amount: integer }) },
    }),
  },
  income: { type: ["integer", "null"] },
  financeIncome: { type: ["integer", "null"] },
  expenses: { type: ["integer", "null"] },
  emis: integer,
  extra: integer,
  pace: payoff,
  faster: payoff,
  first: { type: ["string", "null"] },
  advice: orNull(object({ summary: text, tips: { type: "array", items: object({ title: text, detail: text, saves: integer }) }, at: text })),
});

/** Loans, EMIs and the plan to be debt free (D-42, docs/14-api-contracts.md §loans). Names and amounts are never logged. */
export async function loanRoutes(app: FastifyInstance, opts: { auth: AuthService; loans: LoanService }) {
  const { loans } = opts;
  const user = requireUser(opts.auth);
  const config = { rateLimit: { max: 120, timeWindow: 60_000 } };
  const params = object({ id });

  app.get("/loans", { onRequest: user, schema: { response: { 200: response } } }, async (request) => loans.list(authOf(request).user.id));

  app.put<{ Params: { id: string }; Body: LoanInput }>("/loans/:id", { onRequest: user, config, schema: { params, body: loan } }, async (request, reply) => {
    await loans.save(authOf(request).user.id, request.params.id, request.body);
    return reply.code(204).send();
  });

  app.delete<{ Params: { id: string } }>("/loans/:id", { onRequest: user, config, schema: { params } }, async (request, reply) => {
    await loans.remove(authOf(request).user.id, request.params.id);
    return reply.code(204).send();
  });

  app.post<{ Params: { id: string }; Body: PaymentInput }>("/loans/:id/payments", { onRequest: user, config, schema: { params, body: payment } }, async (request, reply) => {
    await loans.pay(authOf(request).user.id, request.params.id, request.body);
    return reply.code(204).send();
  });

  app.delete<{ Params: { id: string; paymentId: string } }>("/loans/:id/payments/:paymentId", { onRequest: user, config, schema: { params: object({ id, paymentId: id }) } }, async (request, reply) => {
    await loans.undo(authOf(request).user.id, request.params.id, request.params.paymentId);
    return reply.code(204).send();
  });

  app.put<{ Body: { income: number | null; extra: number } }>(
    "/loan-plan",
    { onRequest: user, config, schema: { body: object({ income: { type: ["integer", "null"], minimum: 1, maximum: AMOUNT_MAX }, extra: { type: "integer", minimum: 0, maximum: AMOUNT_MAX } }) } },
    async (request, reply) => {
      await loans.setPlan(authOf(request).user.id, request.body);
      return reply.code(204).send();
    },
  );

  // The answer takes some seconds; the app then reads the loans again.
  app.post("/loan-plan/advice", { onRequest: user, config: { rateLimit: { max: 10, timeWindow: 60_000 } } }, async (request, reply) => {
    await loans.askAdvice(authOf(request).user.id);
    return reply.code(204).send();
  });
}
