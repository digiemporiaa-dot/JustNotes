-- Clock alarms (owner, 2026-12-22, D-38). They ring on the user's own phone; kept here so the people the user is
-- connected with can see them.
CREATE TABLE "clock_alarms" (
    "id" UUID NOT NULL,
    "user_id" UUID NOT NULL,
    "minute" SMALLINT NOT NULL,
    "days" SMALLINT NOT NULL,
    "label" TEXT NOT NULL DEFAULT '',
    "enabled" BOOLEAN NOT NULL,
    "sound" TEXT NOT NULL,
    "task" TEXT NOT NULL,
    "snooze_minutes" SMALLINT NOT NULL,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updated_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "clock_alarms_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "clock_alarms_minute_check" CHECK ("minute" BETWEEN 0 AND 1439),
    CONSTRAINT "clock_alarms_days_check" CHECK ("days" BETWEEN 0 AND 127),
    CONSTRAINT "clock_alarms_label_check" CHECK (char_length("label") <= 40),
    CONSTRAINT "clock_alarms_sound_check" CHECK ("sound" IN ('nature', 'ringtone')),
    CONSTRAINT "clock_alarms_task_check" CHECK ("task" IN ('shake', 'sums')),
    CONSTRAINT "clock_alarms_snooze_check" CHECK ("snooze_minutes" BETWEEN 0 AND 30)
);
CREATE INDEX "clock_alarms_user_id_minute_idx" ON "clock_alarms"("user_id", "minute");
ALTER TABLE "clock_alarms" ADD CONSTRAINT "clock_alarms_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
