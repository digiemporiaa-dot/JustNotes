-- Monthly finance (owner, 2026-12-23, D-39). Each user's own income, expenses and money put aside, seen also by the
-- people they are connected with. Amounts are whole paise. Kept until the user removes them.
CREATE TABLE "finance_entries" (
    "id" UUID NOT NULL,
    "user_id" UUID NOT NULL,
    "day" DATE NOT NULL,
    "kind" TEXT NOT NULL,
    "amount" INTEGER NOT NULL,
    "category" TEXT NOT NULL,
    "note" TEXT NOT NULL DEFAULT '',
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "finance_entries_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "finance_entries_kind_check" CHECK ("kind" IN ('income', 'expense', 'saving')),
    CONSTRAINT "finance_entries_amount_check" CHECK ("amount" BETWEEN 1 AND 2000000000),
    CONSTRAINT "finance_entries_category_check" CHECK ("category" ~ '^[a-z]{2,20}$'),
    CONSTRAINT "finance_entries_note_check" CHECK (char_length("note") <= 60)
);
CREATE INDEX "finance_entries_user_id_day_idx" ON "finance_entries"("user_id", "day");

-- The user's saving goal for a month, and how many AI tips they asked for on the last day they did.
CREATE TABLE "finance_plans" (
    "user_id" UUID NOT NULL,
    "goal" INTEGER,
    "tips_day" DATE,
    "tips_used" SMALLINT NOT NULL DEFAULT 0,
    CONSTRAINT "finance_plans_pkey" PRIMARY KEY ("user_id"),
    CONSTRAINT "finance_plans_goal_check" CHECK ("goal" BETWEEN 1 AND 2000000000)
);

-- The last AI tips for each month.
CREATE TABLE "finance_tips" (
    "user_id" UUID NOT NULL,
    "month" DATE NOT NULL,
    "content" JSONB NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "finance_tips_pkey" PRIMARY KEY ("user_id", "month")
);

-- AI companies the administrator set up. The key is encrypted with ADMIN_TOTP_ENC_KEY and never shown again.
CREATE TABLE "ai_providers" (
    "provider" TEXT NOT NULL,
    "model" TEXT NOT NULL,
    "key_enc" BYTEA NOT NULL,
    "key_hint" TEXT NOT NULL,
    "active" BOOLEAN NOT NULL DEFAULT false,
    "updated_by" UUID NOT NULL,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "ai_providers_pkey" PRIMARY KEY ("provider"),
    CONSTRAINT "ai_providers_provider_check" CHECK ("provider" IN ('claude', 'openai', 'gemini'))
);
CREATE UNIQUE INDEX "ai_providers_one_active" ON "ai_providers"("active") WHERE "active";

ALTER TABLE "finance_entries" ADD CONSTRAINT "finance_entries_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "finance_plans" ADD CONSTRAINT "finance_plans_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "finance_tips" ADD CONSTRAINT "finance_tips_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
