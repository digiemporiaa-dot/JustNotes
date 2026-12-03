-- Revert of call recording (D-33, testing only — owner 2026-12-03 "isko revert krdo"). The create migrations
-- 20261202120000 and 20261202130000 already ran on the server, so the table is dropped here rather than by
-- deleting those migrations (which would make `prisma migrate deploy` fail on the missing history).
DROP TABLE IF EXISTS "call_recordings";
