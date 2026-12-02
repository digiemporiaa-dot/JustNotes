import { describe, expect, it } from "vitest";
import { fmt } from "../src/admin/views.js";

describe("Admin Console times", () => {
  it("shows India Standard Time (UTC+05:30), owner 2026-12-02", () => {
    expect(fmt(new Date(Date.UTC(2026, 11, 2, 11, 37)))).toBe("2026-12-02 17:07 IST");
    // Crosses midnight into the next day.
    expect(fmt(new Date(Date.UTC(2026, 11, 31, 19, 0)))).toBe("2027-01-01 00:30 IST");
    expect(fmt(null)).toBe("—");
  });
});
