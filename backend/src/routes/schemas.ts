/** JSON schema parts that several routes share. Each is the whole rule: what is not listed is refused. */

export const MINUTE = 60_000;

export const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
export const uuid = { type: "string", pattern: UUID } as const;
export const day = { type: "string", pattern: "^\\d{4}-\\d{2}-\\d{2}$" } as const;
export const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id: uuid } } as const;
export const emptyBody = { type: "object", additionalProperties: false, properties: {} } as const;

/** An object in which every property is required. */
export const object = <P extends Record<string, unknown>>(properties: P) =>
  ({ type: "object", additionalProperties: false, required: Object.keys(properties), properties }) as const;
export const orNull = (schema: Record<string, unknown>) => ({ anyOf: [schema, { type: "null" }] });
