-- Daily water and medicine reminders (owner, 2026-12-22, D-37). Each user's own plan and what they drank or took, seen
-- also by the people they are connected with. Drinks and doses are deleted after 30 days (RetentionService).
CREATE TABLE "water_plans" (
    "user_id" UUID NOT NULL,
    "enabled" BOOLEAN NOT NULL DEFAULT false,
    "goal" SMALLINT NOT NULL,
    "start_minute" SMALLINT NOT NULL,
    "end_minute" SMALLINT NOT NULL,
    "interval_minutes" SMALLINT NOT NULL,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "water_plans_pkey" PRIMARY KEY ("user_id"),
    CONSTRAINT "water_plans_goal_check" CHECK ("goal" BETWEEN 1 AND 20),
    CONSTRAINT "water_plans_times_check" CHECK ("start_minute" BETWEEN 0 AND 1439 AND "end_minute" BETWEEN 0 AND 1439 AND "start_minute" < "end_minute"),
    CONSTRAINT "water_plans_interval_check" CHECK ("interval_minutes" BETWEEN 30 AND 480)
);
CREATE TABLE "water_drinks" (
    "id" UUID NOT NULL,
    "user_id" UUID NOT NULL,
    "day" DATE NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "water_drinks_pkey" PRIMARY KEY ("id")
);
CREATE INDEX "water_drinks_user_id_day_idx" ON "water_drinks"("user_id", "day");
CREATE INDEX "water_drinks_day_idx" ON "water_drinks"("day");

CREATE TABLE "medicines" (
    "id" UUID NOT NULL,
    "user_id" UUID NOT NULL,
    "name" TEXT NOT NULL,
    "dose" TEXT NOT NULL DEFAULT '',
    "times" INTEGER[] NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "medicines_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "medicines_name_check" CHECK (char_length("name") BETWEEN 1 AND 60),
    CONSTRAINT "medicines_dose_check" CHECK (char_length("dose") <= 60),
    CONSTRAINT "medicines_times_check" CHECK (cardinality("times") BETWEEN 1 AND 8 AND 0 <= ALL ("times") AND 1439 >= ALL ("times"))
);
CREATE INDEX "medicines_user_id_created_at_idx" ON "medicines"("user_id", "created_at");

CREATE TABLE "medicine_doses" (
    "medicine_id" UUID NOT NULL,
    "day" DATE NOT NULL,
    "minute" SMALLINT NOT NULL,
    "status" TEXT NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "medicine_doses_pkey" PRIMARY KEY ("medicine_id", "day", "minute"),
    CONSTRAINT "medicine_doses_minute_check" CHECK ("minute" BETWEEN 0 AND 1439),
    CONSTRAINT "medicine_doses_status_check" CHECK ("status" IN ('taken', 'skipped'))
);
CREATE INDEX "medicine_doses_day_idx" ON "medicine_doses"("day");

ALTER TABLE "water_plans" ADD CONSTRAINT "water_plans_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "water_drinks" ADD CONSTRAINT "water_drinks_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "medicines" ADD CONSTRAINT "medicines_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "medicine_doses" ADD CONSTRAINT "medicine_doses_medicine_id_fkey" FOREIGN KEY ("medicine_id") REFERENCES "medicines"("id") ON DELETE CASCADE ON UPDATE CASCADE;
