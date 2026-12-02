-- Call recording (owner 2026-12-02, provisional/testing — D-33). Audio only, consent shown to both, 7-day retention.
CREATE TABLE "call_recordings" (
    "id" UUID NOT NULL,
    "call_id" UUID,
    "uploader_user_id" UUID NOT NULL,
    "peer_user_id" UUID NOT NULL,
    "kind" TEXT NOT NULL,
    "size_bytes" INTEGER NOT NULL,
    "duration_sec" INTEGER,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "call_recordings_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "call_recordings_kind_check" CHECK ("kind" IN ('voice', 'video'))
);
CREATE INDEX "call_recordings_created_at_idx" ON "call_recordings" ("created_at");
ALTER TABLE "call_recordings" ADD CONSTRAINT "call_recordings_call_id_fkey" FOREIGN KEY ("call_id") REFERENCES "calls"("id") ON DELETE SET NULL ON UPDATE CASCADE;
ALTER TABLE "call_recordings" ADD CONSTRAINT "call_recordings_uploader_user_id_fkey" FOREIGN KEY ("uploader_user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "call_recordings" ADD CONSTRAINT "call_recordings_peer_user_id_fkey" FOREIGN KEY ("peer_user_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
