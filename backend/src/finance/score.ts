/** One month's sums, in paise. */
export interface MonthTotals {
  income: number;
  expense: number;
  /** Put aside on purpose (deposit, SIP, gold): still the user's money, so not an expense. */
  putAside: number;
}

/** What the month left over: income less expenses. Negative when more was spent than came in. */
export const saved = (t: MonthTotals): number => t.income - t.expense;

export interface Score {
  total: number;
  /** Up to 50: the share of the income saved; 30 % or more gives all. */
  saving: number;
  /** Up to 30: how much of the saving goal was reached (a fifth of the income when no goal is set). */
  goal: number;
  /** Up to 20: saving as large a share as the month before; null when that month had no income. */
  better: number | null;
}

const FULL_RATE = 0.3;
const DEFAULT_GOAL = 0.2;
/** Saving this much smaller a share than last month gives nothing for [Score.better]. */
const WORSE = 0.1;

/**
 * The month's score, 0 to 100 (D-39, owner: a fixed rule, the same for everyone and without AI). Null without income.
 * In a first month the other two parts count for the whole.
 */
export function score(month: MonthTotals, before: MonthTotals | null, goal: number | null): Score | null {
  if (month.income <= 0) return null;
  const part = (x: number) => Math.min(1, Math.max(0, x));
  const rate = saved(month) / month.income;
  const saving = Math.round(50 * part(rate / FULL_RATE));
  const reached = Math.round(30 * part(saved(month) / (goal ?? month.income * DEFAULT_GOAL)));
  if (!before || before.income <= 0) return { total: Math.round(((saving + reached) * 100) / 80), saving, goal: reached, better: null };
  const change = rate - saved(before) / before.income;
  // Someone who already saves the full share need not beat themselves every month.
  const better = rate >= FULL_RATE ? 20 : Math.round(20 * part(1 + change / WORSE));
  return { total: saving + reached + better, saving, goal: reached, better };
}
