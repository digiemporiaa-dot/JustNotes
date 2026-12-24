-- The expense the user typed for an EMI, which the payment stands for (D-42). Until now such a payment took the id of that
-- expense, so taking the payment back deleted what the user had written.
ALTER TABLE "loan_payments" ADD COLUMN "entry_id" UUID;

-- An expense made with its payment is written at the same moment; an older one was typed.
UPDATE "loan_payments" p SET "entry_id" = p."id"
FROM "finance_entries" e
WHERE e."id" = p."id" AND e."created_at" < p."created_at" - INTERVAL '1 minute';

CREATE INDEX "loan_payments_entry_id_idx" ON "loan_payments" ("entry_id");
