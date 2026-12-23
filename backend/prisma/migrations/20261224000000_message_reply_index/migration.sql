-- Brought back (owner 2026-12-23, audit): dropped with the rollback of 2026-12-03. messages.reply_to_id references
-- messages.id with ON DELETE SET NULL, so without it every message delete scans the whole table for replies.
-- Partial, like messages_seen_at_idx; not expressible in schema.prisma.
CREATE INDEX IF NOT EXISTS "messages_reply_to_id_idx" ON "messages" ("reply_to_id") WHERE "reply_to_id" IS NOT NULL;
