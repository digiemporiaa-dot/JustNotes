-- Audit 2026-12-02: messages.reply_to_id references messages.id with ON DELETE SET NULL, so every message delete
-- (exit rule, 24 h backstop, disappearing timer) had to scan the whole table for replies to it. Partial, like
-- messages_seen_at_idx: most messages are not replies. Not expressible in schema.prisma (partial index), as before.
CREATE INDEX "messages_reply_to_id_idx" ON "messages" ("reply_to_id") WHERE "reply_to_id" IS NOT NULL;
