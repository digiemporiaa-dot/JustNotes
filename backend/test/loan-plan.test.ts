import { describe, expect, it } from "vitest";
import { dueAfter, emisLeft, nextEmi, owed, payFirst, payoff, type Debt } from "../src/loans/plan.js";

const debt = (emi: number, rate: number | null, count: number, due = "2026-12-28"): Debt => ({ emi, rate, balance: owed(emi, rate, count), due });

describe("loan plan", () => {
  it("knows what is owed as a bank does", () => {
    // 10 lakh at 9 % for 240 months is an EMI of ₹8,997.26.
    expect(Math.abs(owed(8_997_26, 900, 240) - 10_00_000_00)).toBeLessThan(100_00);
    expect(owed(5_000_00, null, 12)).toBe(60_000_00);
    expect(owed(5_000_00, 0, 12)).toBe(60_000_00);
  });

  it("finishes in just the EMIs it was made for", () => {
    for (const emi of [1_00, 999_99, 12_345_67, 90_000_00])
      for (const [rate, counts] of [[null, [1, 2, 60, 480]], [0, [1, 9]], [725, [1, 12, 240, 360]], [1050, [1, 84, 360]], [2400, [1, 36, 84]], [4200, [1, 12, 36]]] as [number | null, number[]][])
        for (const n of counts) expect(emisLeft(debt(emi, rate, n)), `${emi} ${rate} ${n}`).toBe(n);
  });

  it("splits an EMI into interest and principal, and never leaves a few rupees behind", () => {
    expect(nextEmi({ emi: 10_000_00, rate: 1200, balance: 1_00_000_00 })).toEqual({ amount: 10_000_00, principal: 9_000_00 });
    expect(nextEmi({ emi: 10_000_00, rate: 1200, balance: 4_000_00 })).toEqual({ amount: 4_040_00, principal: 4_000_00 });
    expect(nextEmi({ emi: 10_000_00, rate: null, balance: 10_050_00 })).toEqual({ amount: 10_050_00, principal: 10_050_00 });
  });

  it("says when the loans end, and how much sooner with extra money", () => {
    const loans = [debt(20_000_00, 850, 120), debt(5_000_00, 1800, 24, "2027-01-05")];
    const pace = payoff(loans, "2026-12-23", null)!;
    expect(pace).toMatchObject({ months: 120, freeBy: "2036-11" });
    // Interest is what the EMIs come to less what was owed.
    expect(Math.abs(pace.interest - (20_000_00 * 120 + 5_000_00 * 24 - loans[0]!.balance - loans[1]!.balance))).toBeLessThan(200);
    const rolled = payoff(loans, "2026-12-23", 0)!;
    const faster = payoff(loans, "2026-12-23", 10_000_00)!;
    expect(rolled.months).toBeLessThan(pace.months);
    expect(faster.months).toBeLessThan(rolled.months);
    expect(faster.interest).toBeLessThan(rolled.interest);
    // The loans given are not changed.
    expect(loans[1]!.balance).toBe(owed(5_000_00, 1800, 24));
    // Without rates every rupee paid extra is simply one less to pay.
    expect(payoff([debt(1_000_00, null, 10)], "2026-12-23", 1_000_00)).toEqual({ months: 5, freeBy: "2027-04", interest: 0 });
    // An overdue EMI counts for this month.
    expect(payoff([debt(1_000_00, null, 2, "2026-10-05")], "2026-12-23", null)).toMatchObject({ months: 2, freeBy: "2027-01" });
    expect(payoff([], "2026-12-23", 5)).toBeNull();
    expect(payoff([{ ...loans[0]!, balance: 0 }], "2026-12-23", 5)).toBeNull();
  });

  it("puts extra money on the dearest loan first", () => {
    const home = debt(20_000_00, 850, 120);
    const card = debt(3_000_00, 3600, 12);
    expect(payFirst([home, card])).toBe(card);
    expect(payFirst([home, { ...card, balance: 0 }])).toBe(home);
    const [long, short] = [debt(1_000_00, null, 20), debt(1_000_00, null, 5)];
    expect(payFirst([long, short])).toBe(short);
  });

  it("keeps the EMI day over short months", () => {
    expect(dueAfter("2027-01-31", 31)).toBe("2027-02-28");
    expect(dueAfter("2027-02-28", 31)).toBe("2027-03-31");
    expect(dueAfter("2028-01-30", 30)).toBe("2028-02-29");
    expect(dueAfter("2026-12-05", 5)).toBe("2027-01-05");
  });
});
