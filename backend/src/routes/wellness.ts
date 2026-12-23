import type { FastifyInstance } from "fastify";
import { authOf, requireUser } from "../auth/plugin.js";
import type { AuthService } from "../auth/service.js";
import {
  ALARM_LABEL_MAX,
  MEDICINE_TEXT_MAX,
  MEDICINE_TIMES_MAX,
  WATER_GOAL_MAX,
  type AlarmInput,
  type DoseStatus,
  type GivenWaterInput,
  type MedicineInput,
  type WaterPlanInput,
  type WellnessService,
} from "../wellness/service.js";

const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
const id = { type: "string", pattern: UUID } as const;
const day = { type: "string", pattern: "^\\d{4}-\\d{2}-\\d{2}$" } as const;
const minute = { type: "integer", minimum: 0, maximum: 1439 } as const;
const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id } } as const;
const doseParams = { type: "object", required: ["id", "day", "minute"], additionalProperties: false, properties: { id, day, minute } } as const;

const givenPlan = {
  goal: { type: "integer", minimum: 1, maximum: WATER_GOAL_MAX },
  startMinute: minute,
  endMinute: minute,
  intervalMinutes: { type: "integer", minimum: 30, maximum: 480 },
} as const;
const plan = { enabled: { type: "boolean" }, ...givenPlan } as const;
const planKeys = ["enabled", "goal", "startMinute", "endMinute", "intervalMinutes"] as const;
const givenKeys = ["goal", "startMinute", "endMinute", "intervalMinutes"] as const;
const username = { type: "string", minLength: 1, maxLength: 64 } as const;
const personParams = { type: "object", required: ["username"], additionalProperties: false, properties: { username } } as const;
const personIdParams = { type: "object", required: ["username", "id"], additionalProperties: false, properties: { username, id } } as const;
const medicineBody = {
  type: "object",
  additionalProperties: false,
  required: ["name", "dose", "times"],
  properties: {
    name: { type: "string", minLength: 1, maxLength: MEDICINE_TEXT_MAX, pattern: "\\S" },
    dose: { type: "string", maxLength: MEDICINE_TEXT_MAX },
    times: { type: "array", minItems: 1, maxItems: MEDICINE_TIMES_MAX, items: minute },
  },
} as const;
const giver = {
  type: "object",
  additionalProperties: false,
  required: ["username", "nickname"],
  properties: { username: { type: "string" }, nickname: { type: ["string", "null"] } },
} as const;

const alarm = {
  minute,
  days: { type: "integer", minimum: 0, maximum: 127 },
  label: { type: "string", maxLength: ALARM_LABEL_MAX },
  enabled: { type: "boolean" },
  sound: { type: "string", enum: ["nature", "ringtone"] },
  task: { type: "string", enum: ["shake", "sums"] },
  snoozeMinutes: { type: "integer", minimum: 0, maximum: 30 },
} as const;
const alarmKeys = ["minute", "days", "label", "enabled", "sound", "task", "snoozeMinutes"] as const;

const personSchema = {
  type: "object",
  additionalProperties: false,
  required: ["mine", "username", "nickname", "avatar", "water", "givenWater", "medicines", "alarms"],
  properties: {
    mine: { type: "boolean" },
    username: { type: "string" },
    nickname: { type: ["string", "null"] },
    avatar: { type: ["string", "null"] },
    water: {
      type: "object",
      additionalProperties: false,
      required: [...planKeys, "drinks"],
      properties: {
        ...plan,
        drinks: { type: "array", items: { type: "object", additionalProperties: false, required: ["id", "at"], properties: { id: { type: "string" }, at: { type: "string" } } } },
      },
    },
    givenWater: { type: "array", items: { type: "object", additionalProperties: false, required: [...givenKeys, "setBy"], properties: { ...givenPlan, setBy: giver } } },
    alarms: { type: "array", items: { type: "object", additionalProperties: false, required: ["id", ...alarmKeys], properties: { id: { type: "string" }, ...alarm } } },
    medicines: {
      type: "array",
      items: {
        type: "object",
        additionalProperties: false,
        required: ["id", "name", "dose", "times", "setBy", "doses"],
        properties: {
          id: { type: "string" },
          name: { type: "string" },
          dose: { type: "string" },
          times: { type: "array", items: { type: "integer" } },
          setBy: { anyOf: [giver, { type: "null" }] },
          doses: {
            type: "array",
            items: {
              type: "object",
              additionalProperties: false,
              required: ["minute", "status", "at"],
              properties: { minute: { type: "integer" }, status: { type: "string" }, at: { type: "string" } },
            },
          },
        },
      },
    },
  },
} as const;

/** Daily water and medicine reminders (D-37) and clock alarms (D-38, docs/14-api-contracts.md §wellness). Medicine names are never logged. */
export async function wellnessRoutes(app: FastifyInstance, opts: { auth: AuthService; wellness: WellnessService }) {
  const { wellness } = opts;
  const user = requireUser(opts.auth);
  const config = { rateLimit: { max: 120, timeWindow: 60_000 } };

  app.get<{ Querystring: { day: string } }>(
    "/wellness",
    {
      onRequest: user,
      schema: {
        querystring: { type: "object", required: ["day"], additionalProperties: false, properties: { day } },
        response: { 200: { type: "object", additionalProperties: false, required: ["people"], properties: { people: { type: "array", items: personSchema } } } },
      },
    },
    async (request) => ({ people: await wellness.list(authOf(request).user.id, request.query.day) }),
  );

  app.put<{ Body: WaterPlanInput }>(
    "/wellness/water",
    { onRequest: user, config, schema: { body: { type: "object", additionalProperties: false, required: planKeys, properties: plan } } },
    async (request, reply) => {
      await wellness.setWaterPlan(authOf(request).user.id, request.body);
      return reply.code(204).send();
    },
  );

  app.put<{ Params: { id: string }; Body: { day: string } }>(
    "/wellness/water/drinks/:id",
    { onRequest: user, config, schema: { params: idParams, body: { type: "object", additionalProperties: false, required: ["day"], properties: { day } } } },
    async (request, reply) => {
      await wellness.drink(authOf(request).user.id, request.params.id, request.body.day);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { id: string } }>("/wellness/water/drinks/:id", { onRequest: user, config, schema: { params: idParams } }, async (request, reply) => {
    await wellness.undoDrink(authOf(request).user.id, request.params.id);
    return reply.code(204).send();
  });

  app.put<{ Params: { id: string }; Body: MedicineInput }>(
    "/wellness/medicines/:id",
    {
      onRequest: user,
      config,
      schema: {
        params: idParams,
        body: medicineBody,
      },
    },
    async (request, reply) => {
      await wellness.saveMedicine(authOf(request).user.id, request.params.id, request.body);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { id: string } }>("/wellness/medicines/:id", { onRequest: user, config, schema: { params: idParams } }, async (request, reply) => {
    await wellness.removeMedicine(authOf(request).user.id, request.params.id);
    return reply.code(204).send();
  });

  // Reminders set for a connected person (D-40), seen only by the two.
  app.put<{ Params: { username: string; id: string }; Body: MedicineInput }>(
    "/wellness/people/:username/medicines/:id",
    { onRequest: user, config, schema: { params: personIdParams, body: medicineBody } },
    async (request, reply) => {
      await wellness.saveMedicineFor(authOf(request).user.id, request.params.username, request.params.id, request.body);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { username: string; id: string } }>(
    "/wellness/people/:username/medicines/:id",
    { onRequest: user, config, schema: { params: personIdParams } },
    async (request, reply) => {
      await wellness.removeMedicineFor(authOf(request).user.id, request.params.username, request.params.id);
      return reply.code(204).send();
    },
  );

  app.put<{ Params: { username: string }; Body: GivenWaterInput }>(
    "/wellness/people/:username/water",
    { onRequest: user, config, schema: { params: personParams, body: { type: "object", additionalProperties: false, required: givenKeys, properties: givenPlan } } },
    async (request, reply) => {
      await wellness.setWaterFor(authOf(request).user.id, request.params.username, request.body);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { username: string } }>("/wellness/people/:username/water", { onRequest: user, config, schema: { params: personParams } }, async (request, reply) => {
    await wellness.removeWaterFor(authOf(request).user.id, request.params.username);
    return reply.code(204).send();
  });

  /** Refuses the water reminders that person set for the user. */
  app.delete<{ Params: { username: string } }>("/wellness/water/from/:username", { onRequest: user, config, schema: { params: personParams } }, async (request, reply) => {
    await wellness.refuseWaterFrom(authOf(request).user.id, request.params.username);
    return reply.code(204).send();
  });

  app.put<{ Params: { id: string }; Body: AlarmInput }>(
    "/wellness/alarms/:id",
    { onRequest: user, config, schema: { params: idParams, body: { type: "object", additionalProperties: false, required: alarmKeys, properties: alarm } } },
    async (request, reply) => {
      await wellness.saveAlarm(authOf(request).user.id, request.params.id, request.body);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { id: string } }>("/wellness/alarms/:id", { onRequest: user, config, schema: { params: idParams } }, async (request, reply) => {
    await wellness.removeAlarm(authOf(request).user.id, request.params.id);
    return reply.code(204).send();
  });

  app.put<{ Params: { id: string; day: string; minute: number }; Body: { status: DoseStatus } }>(
    "/wellness/medicines/:id/doses/:day/:minute",
    {
      onRequest: user,
      config,
      schema: {
        params: doseParams,
        body: { type: "object", additionalProperties: false, required: ["status"], properties: { status: { type: "string", enum: ["taken", "skipped"] } } },
      },
    },
    async (request, reply) => {
      const p = request.params;
      await wellness.setDose(authOf(request).user.id, p.id, p.day, p.minute, request.body.status);
      return reply.code(204).send();
    },
  );

  app.delete<{ Params: { id: string; day: string; minute: number } }>(
    "/wellness/medicines/:id/doses/:day/:minute",
    { onRequest: user, config, schema: { params: doseParams } },
    async (request, reply) => {
      const p = request.params;
      await wellness.setDose(authOf(request).user.id, p.id, p.day, p.minute, null);
      return reply.code(204).send();
    },
  );
}
