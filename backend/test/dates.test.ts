import { describe, expect, it } from "vitest";
import { calendarDay, isoDay } from "../src/dates.js";

describe("calendar days", () => {
  it("reads real days as midnight UTC and writes them the same way", () => {
    expect(calendarDay("2028-02-29").toISOString()).toBe("2028-02-29T00:00:00.000Z");
    expect(isoDay(new Date("2026-12-31T23:59:59.999Z"))).toBe("2026-12-31");
  });

  it("refuses days that do not exist, also those JavaScript would move to the next month", () => {
    for (const value of ["2026-02-30", "2026-02-29", "2026-13-01", "2026-00-10", "2026-1-1", "", "today"]) {
      expect(() => calendarDay(value), value).toThrow(expect.objectContaining({ statusCode: 400, code: "VALIDATION_FAILED" }));
    }
  });
});
