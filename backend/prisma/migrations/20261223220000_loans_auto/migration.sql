-- EMIs are marked as paid and added to the month's expenses by themselves on their day (owner, 2026-12-23, D-42).
-- Only those due on or after this day; NULL = the user marks each one.
ALTER TABLE "loans" ADD COLUMN "auto_from" DATE DEFAULT CURRENT_DATE;
ALTER TABLE "loans" ALTER COLUMN "auto_from" DROP DEFAULT;
