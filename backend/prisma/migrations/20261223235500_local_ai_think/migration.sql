-- Whether the local AI thinks before it answers (owner, 2026-12-23, D-43). Off: faster.
ALTER TABLE "ai_providers" ADD COLUMN "think" BOOLEAN NOT NULL DEFAULT false;
