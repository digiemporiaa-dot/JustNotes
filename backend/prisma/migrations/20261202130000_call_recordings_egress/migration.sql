-- Server-side call recording via LiveKit Egress (D-33, Option 2): the file is produced by the egress job,
-- finalised on the egress_ended webhook. A row starts as "recording" and becomes "ready" or "failed".
ALTER TABLE "call_recordings" ALTER COLUMN "size_bytes" SET DEFAULT 0;
ALTER TABLE "call_recordings" ADD COLUMN "egress_id" TEXT;
ALTER TABLE "call_recordings" ADD COLUMN "status" TEXT NOT NULL DEFAULT 'recording';
CREATE UNIQUE INDEX "call_recordings_egress_id_key" ON "call_recordings" ("egress_id");
