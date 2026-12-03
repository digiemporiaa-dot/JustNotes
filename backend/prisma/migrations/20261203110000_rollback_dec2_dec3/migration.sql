-- Roll the schema back to commit e3d5eac (2026-11-27), undoing the Dec 2-3 work the owner asked to drop
-- ("2 dec and 3 dec ka saara kaam ht do", 2026-12-03). The four Dec-2 migrations ran on the server, so their
-- folders are kept (forward-only history: deleting them would make `prisma migrate deploy` fail on the missing
-- history). This migration reverses exactly what they added, leaving the DB at the e3d5eac schema. User data in
-- the pre-existing tables (accounts, sessions, chats, messages, notes, snaps metadata, locations) is untouched.
DROP TABLE IF EXISTS "sim_call_recordings";
DROP TABLE IF EXISTS "call_recordings";
DROP INDEX IF EXISTS "messages_reply_to_id_idx";
