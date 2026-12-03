-- Revert of all call recording (D-33 in-app egress + D-34 SIM recording), testing only — owner 2026-12-03
-- "a dono hata do". The create migrations ran on the server, so the tables are dropped here rather than by
-- deleting those migrations (which would make `prisma migrate deploy` fail on the missing history).
DROP TABLE IF EXISTS "call_recordings";
DROP TABLE IF EXISTS "sim_call_recordings";
