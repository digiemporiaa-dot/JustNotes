-- Water and medicine reminders set for a connected person (owner, 2026-12-23, D-40): seen only by the two of them.
ALTER TABLE "medicines" ADD COLUMN "set_by_id" UUID;
ALTER TABLE "medicines" ADD CONSTRAINT "medicines_set_by_check" CHECK ("set_by_id" <> "user_id");
ALTER TABLE "medicines" ADD CONSTRAINT "medicines_set_by_id_fkey" FOREIGN KEY ("set_by_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;

CREATE TABLE "given_water_plans" (
    "user_id" UUID NOT NULL,
    "set_by_id" UUID NOT NULL,
    "goal" SMALLINT NOT NULL,
    "start_minute" SMALLINT NOT NULL,
    "end_minute" SMALLINT NOT NULL,
    "interval_minutes" SMALLINT NOT NULL,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "given_water_plans_pkey" PRIMARY KEY ("user_id", "set_by_id"),
    CONSTRAINT "given_water_plans_set_by_check" CHECK ("set_by_id" <> "user_id"),
    CONSTRAINT "given_water_plans_goal_check" CHECK ("goal" BETWEEN 1 AND 20),
    CONSTRAINT "given_water_plans_times_check" CHECK ("start_minute" BETWEEN 0 AND 1439 AND "end_minute" BETWEEN 0 AND 1439 AND "start_minute" < "end_minute"),
    CONSTRAINT "given_water_plans_interval_check" CHECK ("interval_minutes" BETWEEN 30 AND 480)
);
ALTER TABLE "given_water_plans" ADD CONSTRAINT "given_water_plans_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "given_water_plans" ADD CONSTRAINT "given_water_plans_set_by_id_fkey" FOREIGN KEY ("set_by_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
