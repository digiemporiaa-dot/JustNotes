/** What a loan still needs (D-42). Amounts are paise, [rate] is hundredths of a percent a year, [due] is YYYY-MM-DD. */
export interface Debt {
  emi: number;
  rate: number | null;
  balance: number;
  due: string;
}
export interface Payoff {
  /** Monthly payments until nothing is owed. */
  months: number;
  /** The month of the last one, YYYY-MM. */
  freeBy: string;
  /** Interest still to pay, on the loans whose rate is known. */
  interest: number;
}

/** Longer than any loan here can last. */
const MONTHS_CAP = 1200;
const monthly = (rate: number | null) => (rate ?? 0) / 120_000;

/** What is owed when [count] EMIs are left. Without a rate it is simply all of them. */
export function owed(emi: number, rate: number | null, count: number): number {
  const i = monthly(rate);
  return Math.round(i === 0 ? emi * count : (emi * (1 - (1 + i) ** -count)) / i);
}

/** The next EMI: what is paid and how much of it comes off the balance. A last bit too small for its own EMI goes with it. */
export function nextEmi(d: Pick<Debt, "emi" | "rate" | "balance">): { amount: number; principal: number } {
  const interest = Math.round(d.balance * monthly(d.rate));
  const rest = d.balance + interest - d.emi;
  if (rest <= Math.min(d.emi / 2, Math.max(100, d.emi / 100))) return { amount: d.balance + interest, principal: d.balance };
  return { amount: d.emi, principal: d.emi - interest };
}

export function emisLeft(d: Pick<Debt, "emi" | "rate" | "balance">): number {
  let balance = d.balance;
  let n = 0;
  while (balance > 0) {
    if (n === MONTHS_CAP) return Number.POSITIVE_INFINITY;
    balance -= nextEmi({ ...d, balance }).principal;
    n++;
  }
  return n;
}

const monthNumber = (day: string) => Number(day.slice(0, 4)) * 12 + Number(day.slice(5, 7)) - 1;
const monthName = (n: number) => `${Math.floor(n / 12)}-${String((n % 12) + 1).padStart(2, "0")}`;

/** The loan extra money saves the most on: the highest rate, and of equals the one finished soonest. */
export function payFirst<T extends Debt>(debts: T[]): T | null {
  return debts.filter((d) => d.balance > 0).sort((a, b) => (b.rate ?? 0) - (a.rate ?? 0) || a.balance - b.balance)[0] ?? null;
}

/**
 * Runs the loans to their end, month by month from [today]'s. With [extra] (0 counts too) it is put on the loan of
 * [payFirst], together with the EMIs of loans that are finished; with null every loan just gets its EMI.
 */
export function payoff(debts: Debt[], today: string, extra: number | null): Payoff | null {
  const now = monthNumber(today);
  const open = debts.filter((d) => d.balance > 0).map((d) => ({ ...d, from: Math.max(0, monthNumber(d.due) - now) }));
  if (open.length === 0) return null;
  let interest = 0;
  let freed = 0;
  for (let k = 0; k < MONTHS_CAP; k++) {
    let pool = extra === null ? 0 : extra + freed;
    for (const d of open) {
      if (d.balance === 0 || k < d.from) continue;
      const { amount, principal } = nextEmi(d);
      interest += amount - principal;
      d.balance -= principal;
      if (d.balance === 0) {
        freed += d.emi;
        if (extra !== null) pool += Math.max(0, d.emi - amount);
      }
    }
    for (let d = payFirst(open.filter((o) => k >= o.from)); pool > 0 && d; d = payFirst(open.filter((o) => k >= o.from))) {
      const part = Math.min(pool, d.balance);
      d.balance -= part;
      pool -= part;
      if (d.balance === 0) freed += d.emi;
    }
    if (open.every((d) => d.balance === 0)) return { months: k + 1, freeBy: monthName(now + k), interest };
  }
  return null;
}

/** The EMI day a month after [due]; [dueDay] 31 is the last day of a shorter month. */
export function dueAfter(due: string, dueDay: number): string {
  const n = monthNumber(due) + 1;
  const last = new Date(Date.UTC(Math.floor(n / 12), (n % 12) + 1, 0)).getUTCDate();
  return `${monthName(n)}-${String(Math.min(dueDay, last)).padStart(2, "0")}`;
}
