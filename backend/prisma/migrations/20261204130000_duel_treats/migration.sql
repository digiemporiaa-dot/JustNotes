-- Party, Date and Gift buckets (owner, 2026-12-04, D-34). After an Arrow Duel won on health or by reaching 0, one of
-- party, date or gift is picked at random and owed by the loser to the winner. The loser fulfils it with a camera
-- photo; the winner approves it (kept for good, so it is in the database backups) or rejects it (deleted, owed again).
CREATE TABLE "duel_treats" (
    "id" UUID NOT NULL,
    "connection_id" UUID NOT NULL,
    "kind" TEXT NOT NULL,
    "winner_id" UUID NOT NULL,
    "loser_id" UUID NOT NULL,
    "status" TEXT NOT NULL DEFAULT 'owed',
    "photo" BYTEA,
    "created_at" TIMESTAMPTZ(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "submitted_at" TIMESTAMPTZ(3),
    "done_at" TIMESTAMPTZ(3),
    CONSTRAINT "duel_treats_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "duel_treats_kind_check" CHECK ("kind" IN ('party', 'date', 'gift')),
    CONSTRAINT "duel_treats_status_check" CHECK ("status" IN ('owed', 'submitted', 'done')),
    CONSTRAINT "duel_treats_people_check" CHECK ("winner_id" <> "loser_id"),
    CONSTRAINT "duel_treats_photo_check" CHECK (
        ("status" = 'owed' AND "photo" IS NULL) OR ("status" <> 'owed' AND "photo" IS NOT NULL AND octet_length("photo") <= 2097152)
    )
);
CREATE INDEX "duel_treats_connection_id_created_at_idx" ON "duel_treats"("connection_id", "created_at");
ALTER TABLE "duel_treats" ADD CONSTRAINT "duel_treats_connection_id_fkey" FOREIGN KEY ("connection_id") REFERENCES "connections"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "duel_treats" ADD CONSTRAINT "duel_treats_winner_id_fkey" FOREIGN KEY ("winner_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "duel_treats" ADD CONSTRAINT "duel_treats_loser_id_fkey" FOREIGN KEY ("loser_id") REFERENCES "users"("id") ON DELETE CASCADE ON UPDATE CASCADE;
