import { audit } from "../auth/audit.js";
import { decryptSecret, encryptSecret } from "../auth/totp.js";
import { AppError, appError } from "../errors.js";
import type { PrismaClient } from "../generated/prisma/client.js";
import { AI_PROVIDER_INFO, AI_PROVIDERS, AiError, createAiClient, type AiClient, type AiProviderName, type AiTips } from "./client.js";

export interface AiProviderView {
  provider: AiProviderName;
  model: string;
  /** The key's last four characters; null while there is none. */
  keyHint: string | null;
  active: boolean;
  /** Only for the local AI: whether it thinks before it answers. */
  think?: boolean;
}

const invalid = (message: string) => new AppError(400, "VALIDATION_FAILED", message);

/** What to ask: the local AI, slow and with little room, gets the short form where there is one. */
export type AiPrompt = string | { full: string; short: string };

/**
 * The AI companies that can answer (D-39), and the owner's own AI server (D-43). The administrator puts in each one's API key; it is stored encrypted, sent only
 * to that company, and never shown, logged or given to the app.
 */
export class AiService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly encKey: string,
    private readonly client: AiClient = createAiClient(),
    /** Gets the company, the kind of failure and the HTTP status; never the key or what was sent. */
    private readonly onFailure: (extra: Record<string, unknown>) => void = () => {},
    /** Whether this server knows a local AI: without one it is neither offered nor used. */
    private readonly hasLocal = false,
  ) {}

  /** For the Admin Console: every company, set up or not. */
  async list(): Promise<AiProviderView[]> {
    const rows = await this.prisma.aiProvider.findMany({ select: { provider: true, model: true, keyHint: true, active: true, think: true } });
    return AI_PROVIDERS.filter((p) => p !== "local" || this.hasLocal).map((provider) => {
      const row = rows.find((r) => r.provider === provider);
      return { provider, model: row?.model ?? AI_PROVIDER_INFO[provider].defaultModel, keyHint: row?.keyHint ?? null, active: row?.active ?? false, ...(provider === "local" ? { think: row?.think ?? false } : {}) };
    });
  }

  /** The company in use, for the app to name before anything is sent to it; null when there is none. */
  async current(): Promise<{ provider: AiProviderName; company: string } | null> {
    const row = await this.prisma.aiProvider.findFirst({ where: { active: true }, select: { provider: true } });
    if (!row || (row.provider === "local" && !this.hasLocal)) return null;
    const provider = row.provider as AiProviderName;
    return { provider, company: AI_PROVIDER_INFO[provider].company };
  }

  /** Saves a model, whether the local AI thinks first and, unless it is empty, a new key. The first company set up is used at once. */
  async save(name: string, rawModel: string, rawKey: string, adminId: string, wantsThink = false): Promise<void> {
    const provider = this.known(name);
    const model = rawModel.trim() || AI_PROVIDER_INFO[provider].defaultModel;
    const key = rawKey.trim();
    const think = provider === "local" && wantsThink;
    if (!/^[A-Za-z0-9][A-Za-z0-9._:-]{1,79}$/.test(model)) throw invalid("That is not a model name.");
    if (key && !/^[\x21-\x7e]{16,400}$/.test(key)) throw invalid("That does not look like an API key.");
    const old = await this.prisma.aiProvider.findUnique({ where: { provider } });
    if (!old && !key) throw invalid("Enter the API key.");
    const secret = key ? { keyEnc: new Uint8Array(encryptSecret(Buffer.from(key, "utf8"), this.encKey)), keyHint: key.slice(-4) } : null;
    await this.prisma.$transaction(async (tx) => {
      if (old) {
        await tx.aiProvider.update({ where: { provider }, data: { model, think, ...secret, updatedBy: adminId } });
      } else {
        const active = (await tx.aiProvider.count({ where: { active: true } })) === 0;
        await tx.aiProvider.create({ data: { provider, model, think, ...secret!, active, updatedBy: adminId } });
      }
      await audit(tx, { actorType: "admin", actorId: adminId, action: "admin.ai_saved", metadata: { provider, model, newKey: key !== "", ...(provider === "local" ? { think } : {}) } });
    });
  }

  async use(name: string, adminId: string): Promise<void> {
    const provider = this.known(name);
    await this.prisma.$transaction(async (tx) => {
      if (!(await tx.aiProvider.findUnique({ where: { provider }, select: { provider: true } }))) throw invalid("Save its API key first.");
      await tx.aiProvider.updateMany({ where: { active: true }, data: { active: false } });
      await tx.aiProvider.update({ where: { provider }, data: { active: true, updatedBy: adminId } });
      await audit(tx, { actorType: "admin", actorId: adminId, action: "admin.ai_used", metadata: { provider } });
    });
  }

  /** Deletes the company's key. If it was the one in use, there are no tips until another is chosen. */
  async remove(name: string, adminId: string): Promise<void> {
    const provider = this.known(name);
    await this.prisma.$transaction(async (tx) => {
      const { count } = await tx.aiProvider.deleteMany({ where: { provider } });
      if (count > 0) await audit(tx, { actorType: "admin", actorId: adminId, action: "admin.ai_removed", metadata: { provider } });
    });
  }

  /** A real question with made-up numbers. Null when it worked, else what to tell the administrator. */
  async test(name: string): Promise<string | null> {
    const row = await this.prisma.aiProvider.findUnique({ where: { provider: this.known(name) } });
    if (!row) return "Save its API key first.";
    try {
      await this.send(row, "You give short saving tips.", "Income 50000 rupees. Expenses: rent 15000, eating out 9000, travel 4000. Give three short tips.");
      return null;
    } catch (err) {
      const e = err instanceof AiError ? err : new AiError("other");
      const words = {
        key: "The company refused the API key.",
        model: "The company does not know this model.",
        limit: "The key is over its limit, or its account has no credit.",
        answer: "The model did not give a usable answer. Try another model.",
        network: row.provider === "local" ? "The AI server could not be reached, or took longer than 4 minutes. If it thinks first, try without." : "The company could not be reached.",
        other: "The company refused the request. Check the model name.",
      }[e.reason];
      return e.status ? `${words} (HTTP ${e.status})` : words;
    }
  }

  /** Asks the company in use. Throws AI_UNAVAILABLE when there is none or it fails. */
  async ask(system: string, prompt: AiPrompt): Promise<AiTips> {
    const row = await this.prisma.aiProvider.findFirst({ where: { active: true } });
    if (!row) throw appError(503, "AI_UNAVAILABLE");
    try {
      return await this.send(row, system, typeof prompt === "string" ? prompt : row.provider === "local" ? prompt.short : prompt.full);
    } catch (err) {
      const e = err instanceof AiError ? err : new AiError("other");
      this.onFailure({ provider: row.provider, model: row.model, reason: e.reason, status: e.status });
      throw appError(503, "AI_UNAVAILABLE");
    }
  }

  private send(row: { provider: string; model: string; think: boolean; keyEnc: Uint8Array }, system: string, prompt: string): Promise<AiTips> {
    const key = decryptSecret(Buffer.from(row.keyEnc), this.encKey).toString("utf8");
    return this.client({ provider: row.provider as AiProviderName, model: row.model, key, system, prompt, think: row.think });
  }

  private known(name: string): AiProviderName {
    const provider = AI_PROVIDERS.find((p) => p === name);
    if (!provider || (provider === "local" && !this.hasLocal)) throw invalid("Unknown AI company.");
    return provider;
  }
}
