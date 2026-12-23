-- Local AI: the owner's own AI server (owner, 2026-12-23, D-43), one more choice next to the companies.
ALTER TABLE "ai_providers" DROP CONSTRAINT "ai_providers_provider_check";
ALTER TABLE "ai_providers" ADD CONSTRAINT "ai_providers_provider_check" CHECK ("provider" IN ('claude', 'openai', 'gemini', 'local'));
