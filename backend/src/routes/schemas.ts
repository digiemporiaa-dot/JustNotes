/** JSON-schema pieces shared by the route modules (audit 2026-12-02: each file had its own copy). */

/** A lowercase UUID, as the database creates them. */
export const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

/** `/:id` path parameter. */
export const idParams = { type: "object", required: ["id"], additionalProperties: false, properties: { id: { type: "string", pattern: UUID } } } as const;

/** A body that must be `{}`. */
export const emptyBody = { type: "object", additionalProperties: false, properties: {} } as const;
