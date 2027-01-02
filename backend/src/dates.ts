import { appError } from "./errors.js";

export const DAY_MS = 24 * 60 * 60 * 1000;

/** YYYY-MM-DD, in UTC. */
export const isoDay = (d: Date) => d.toISOString().slice(0, 10);

/** Midnight UTC of a day written as YYYY-MM-DD; 400 for a day that does not exist, such as 30 February. */
export function calendarDay(value: string): Date {
  const d = new Date(`${value}T00:00:00.000Z`);
  if (Number.isNaN(d.getTime()) || isoDay(d) !== value) throw appError(400, "VALIDATION_FAILED");
  return d;
}
