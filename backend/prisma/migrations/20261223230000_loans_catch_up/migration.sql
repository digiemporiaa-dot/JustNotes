-- EMIs due before "auto_from" were left to the user, and held up every later EMI of that loan (owner, 2026-12-23, D-42). Now
-- all of them are caught up; only an EMI that was taken back waits: those due up to "auto_hold". "auto_from" is just on or NULL.
ALTER TABLE "loans" ADD COLUMN "auto_hold" DATE;
-- Taking one back set "auto_from" to the day after it; no EMI was added by itself before 2026-12-23.
UPDATE "loans" SET "auto_hold" = "next_due" WHERE "auto_from" = "next_due" + 1 AND "next_due" >= DATE '2026-12-23';
