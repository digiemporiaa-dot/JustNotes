-- Loans and EMIs with a plan to be debt free (owner, 2026-12-23, D-42). Seen by the user alone. Amounts are whole paise.
CREATE TABLE "loans" (
    "id" UUID NOT NULL,
    "user_id" UUID NOT NULL,
    "name" TEXT NOT NULL,
    "kind" TEXT NOT NULL,
    "emi" INTEGER NOT NULL,
    "rate" INTEGER,
    "paid" INTEGER NOT NULL,
    "balance" BIGINT NOT NULL,
    "next_due" DATE NOT NULL,
    "due_day" SMALLINT NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "loans_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "loans_name_check" CHECK (char_length("name") BETWEEN 1 AND 40),
    CONSTRAINT "loans_kind_check" CHECK ("kind" IN ('home', 'car', 'bike', 'personal', 'education', 'gold', 'card', 'gadget', 'family', 'other')),
    CONSTRAINT "loans_emi_check" CHECK ("emi" BETWEEN 100 AND 2000000000),
    CONSTRAINT "loans_rate_check" CHECK ("rate" BETWEEN 0 AND 6000),
    CONSTRAINT "loans_paid_check" CHECK ("paid" BETWEEN 0 AND 1000),
    CONSTRAINT "loans_balance_check" CHECK ("balance" BETWEEN 0 AND 1000000000000),
    CONSTRAINT "loans_due_day_check" CHECK ("due_day" BETWEEN 1 AND 31)
);
CREATE INDEX "loans_user_id_idx" ON "loans"("user_id");

-- EMIs marked as paid and extra payments. "principal" is what each took off the balance, to undo it.
CREATE TABLE "loan_payments" (
    "id" UUID NOT NULL,
    "loan_id" UUID NOT NULL,
    "kind" TEXT NOT NULL,
    "due" DATE,
    "day" DATE NOT NULL,
    "amount" INTEGER NOT NULL,
    "principal" BIGINT NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "loan_payments_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "loan_payments_kind_check" CHECK (("kind" = 'emi' AND "due" IS NOT NULL) OR ("kind" = 'extra' AND "due" IS NULL)),
    CONSTRAINT "loan_payments_amount_check" CHECK ("amount" BETWEEN 1 AND 2000000000)
);
CREATE INDEX "loan_payments_loan_id_created_at_idx" ON "loan_payments"("loan_id", "created_at");

-- What the plan is made from, the last AI advice, and how many times it was asked for on the last day it was.
CREATE TABLE "loan_plans" (
    "user_id" UUID NOT NULL,
    "income" INTEGER,
    "extra" INTEGER NOT NULL DEFAULT 0,
    "advice" JSONB,
    "advice_at" TIMESTAMPTZ(3),
    "asked_day" DATE,
    "asked" SMALLINT NOT NULL DEFAULT 0,
    CONSTRAINT "loan_plans_pkey" PRIMARY KEY ("user_id"),
    CONSTRAINT "loan_plans_income_check" CHECK ("income" BETWEEN 1 AND 2000000000),
    CONSTRAINT "loan_plans_extra_check" CHECK ("extra" BETWEEN 0 AND 2000000000)
);

ALTER TABLE "loans" ADD CONSTRAINT "loans_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "loan_payments" ADD CONSTRAINT "loan_payments_loan_id_fkey" FOREIGN KEY ("loan_id") REFERENCES "loans"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "loan_plans" ADD CONSTRAINT "loan_plans_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
