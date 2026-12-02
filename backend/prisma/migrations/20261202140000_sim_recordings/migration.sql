-- SIM (cellular) call recording (owner 2026-12-02, D-34 — PROVISIONAL / testing). The phone's own call
-- recorder makes the audio file; the app uploads only the recordings of calls placed from its dialpad.
-- No peer app user (the other side is any phone number). 7-day retention, admin playback. Removes cleanly.
CREATE TABLE "sim_call_recordings" (
    "id" UUID NOT NULL,
    "uploader_user_id" UUID NOT NULL,
    -- The dialled number, as typed in the app's dialpad.
    "phone_number" TEXT NOT NULL,
    "direction" TEXT NOT NULL DEFAULT 'outgoing',
    -- The app's own key for this call, so a retried upload cannot store the same recording twice.
    "client_ref" TEXT NOT NULL,
    "started_at" TIMESTAMPTZ(3) NOT NULL,
    "duration_sec" INTEGER,
    "size_bytes" INTEGER NOT NULL DEFAULT 0,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "sim_call_recordings_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "sim_call_recordings_direction_check" CHECK ("direction" IN ('outgoing', 'incoming'))
);
CREATE INDEX "sim_call_recordings_created_at_idx" ON "sim_call_recordings" ("created_at");
CREATE UNIQUE INDEX "sim_call_recordings_uploader_client_ref_key" ON "sim_call_recordings" ("uploader_user_id", "client_ref");
ALTER TABLE "sim_call_recordings" ADD CONSTRAINT "sim_call_recordings_uploader_user_id_fkey" FOREIGN KEY ("uploader_user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
