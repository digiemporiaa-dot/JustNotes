import Anthropic from "@anthropic-ai/sdk";
import { betaZodOutputFormat } from "@anthropic-ai/sdk/helpers/beta/zod";
import { z } from "zod";

export const AI_PROVIDERS = ["claude", "openai", "gemini", "local"] as const;
export type AiProviderName = (typeof AI_PROVIDERS)[number];

/** What the Admin Console offers; the model names come from each company's official SDK (checked 2026-12-23). */
export const AI_PROVIDER_INFO: Record<AiProviderName, { label: string; company: string; defaultModel: string }> = {
  claude: { label: "Claude (Anthropic)", company: "Anthropic", defaultModel: "claude-opus-5-6" },
  openai: { label: "ChatGPT (OpenAI)", company: "OpenAI", defaultModel: "gpt-6.1-terra" },
  gemini: { label: "Gemini (Google)", company: "Google", defaultModel: "gemini-3.8-flash" },
  // The app puts this name into "Sends ... to %s, without your name." (D-43).
  local: { label: "Local AI (your own server)", company: "the app's own AI server", defaultModel: "qwen3-fast:latest" },
};

export const tipsSchema = z.object({
  summary: z.string().describe("Two or three sentences on how things stand"),
  tips: z
    .array(
      z.object({
        title: z.string().describe("At most eight words"),
        detail: z.string().describe("One to three sentences"),
        savesRupees: z.number().describe("Whole rupees a month this could save, 0 when it cannot be estimated"),
      }),
    )
    .describe("Three to five tips, the most useful first"),
});
export type AiTips = z.infer<typeof tipsSchema>;

export interface AiRequest {
  provider: AiProviderName;
  model: string;
  key: string;
  system: string;
  prompt: string;
  /** Only for the local AI: think before answering. */
  think?: boolean;
}

/** Why a request failed, in words that are safe to log and to show the administrator: never the key or what was sent. */
export class AiError extends Error {
  constructor(
    public readonly reason: "key" | "model" | "limit" | "answer" | "network" | "other",
    public readonly status: number | null = null,
  ) {
    super(`AI request failed: ${reason}`);
    this.name = "AiError";
  }
}

export type AiClient = (request: AiRequest) => Promise<AiTips>;

const TIMEOUT_MS = 60_000;
/** The local AI writes slowly and one answer at a time. Below Node's own 300 s limit for an answer to begin. */
const LOCAL_TIMEOUT_MS = 280_000;
const MAX_TOKENS = 16_000;

/** Asks the chosen company once for tips in the shape of [tipsSchema]. [localUrl]: the owner's own AI server, if there is one. */
export function createAiClient(fetchFn: typeof fetch = fetch, localUrl: string | null = null): AiClient {
  return async (r) => {
    const raw = r.provider === "claude" ? await askClaude(r, fetchFn) : parseJson(await askText(r));
    const parsed = tipsSchema.safeParse(raw);
    if (!parsed.success) throw new AiError("answer");
    return parsed.data;
  };

  function askText(r: AiRequest): Promise<string> {
    if (r.provider === "openai") return askOpenAi(r, fetchFn);
    if (r.provider === "gemini") return askGemini(r, fetchFn);
    if (!localUrl) throw new AiError("network");
    return askLocal(r, fetchFn, localUrl);
  }
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    throw new AiError("answer");
  }
}

function forStatus(status: number): AiError {
  if (status === 401 || status === 403) return new AiError("key", status);
  if (status === 404) return new AiError("model", status);
  // 402: OpenAI and others without credit.
  if (status === 429 || status === 402) return new AiError("limit", status);
  return new AiError("other", status);
}

async function askClaude(r: AiRequest, fetchFn: typeof fetch): Promise<unknown> {
  const client = new Anthropic({ apiKey: r.key, authToken: null, baseURL: "https://api.anthropic.com", fetch: fetchFn, timeout: TIMEOUT_MS, maxRetries: 1 });
  try {
    const response = await client.beta.messages.parse({
      model: r.model,
      max_tokens: MAX_TOKENS,
      system: r.system,
      messages: [{ role: "user", content: r.prompt }],
      output_config: { effort: "medium", format: betaZodOutputFormat(tipsSchema) },
      // A declined request is answered by the model Anthropic recommends instead. Haiku has no such fallback.
      ...(r.model.includes("haiku") ? {} : { betas: ["server-side-fallback-2026-07-01" as const], fallbacks: "default" as const }),
    });
    if (response.stop_reason !== "end_turn") throw new AiError("answer");
    return response.parsed_output;
  } catch (err) {
    if (err instanceof AiError) throw err;
    if (err instanceof Anthropic.APIConnectionError) throw new AiError("network");
    if (err instanceof Anthropic.AuthenticationError || err instanceof Anthropic.PermissionDeniedError) throw new AiError("key", err.status);
    if (err instanceof Anthropic.NotFoundError) throw new AiError("model", err.status);
    if (err instanceof Anthropic.RateLimitError) throw new AiError("limit", err.status);
    if (err instanceof Anthropic.APIError && typeof err.status === "number") throw forStatus(err.status);
    // parse() throws when the answer is not the JSON that was asked for.
    throw new AiError("answer");
  }
}

async function post(fetchFn: typeof fetch, url: string, headers: Record<string, string>, body: unknown, timeoutMs = TIMEOUT_MS): Promise<unknown> {
  let response: Response;
  let json: unknown;
  try {
    response = await fetchFn(url, {
      method: "POST",
      headers: { "content-type": "application/json", ...headers },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(timeoutMs),
      redirect: "error",
    });
    json = await response.json().catch(() => null);
  } catch {
    throw new AiError("network");
  }
  if (response.ok) return json;
  // Google answers a wrong key with 400 and this reason.
  if (response.status === 400 && JSON.stringify(json).includes('"API_KEY_INVALID"')) throw new AiError("key", 400);
  throw forStatus(response.status);
}

function jsonSchema(): Record<string, unknown> {
  const schema: Record<string, unknown> = { ...z.toJSONSchema(tipsSchema) };
  delete schema["$schema"];
  return schema;
}

/** Responses API; `store: false` so OpenAI does not keep the response for later retrieval. */
async function askOpenAi(r: AiRequest, fetchFn: typeof fetch): Promise<string> {
  const json = (await post(fetchFn, "https://api.openai.com/v1/responses", { authorization: `Bearer ${r.key}` }, {
    model: r.model,
    instructions: r.system,
    input: r.prompt,
    max_output_tokens: MAX_TOKENS,
    store: false,
    text: { format: { type: "json_schema", name: "finance_tips", strict: true, schema: jsonSchema() } },
  })) as { status?: string; output?: { type?: string; content?: { type?: string; text?: string }[] }[] } | null;
  if (json?.status !== "completed") throw new AiError("answer");
  const text = (json.output ?? [])
    .filter((o) => o.type === "message")
    .flatMap((o) => o.content ?? [])
    .filter((c) => c.type === "output_text")
    .map((c) => c.text ?? "")
    .join("");
  if (!text) throw new AiError("answer");
  return text;
}

/** Ollama's own chat API behind Open WebUI, which checks the key (D-43). Thinking counts towards
 * `num_predict` and the context, so with it both are larger. */
async function askLocal(r: AiRequest, fetchFn: typeof fetch, baseUrl: string): Promise<string> {
  const json = (await post(fetchFn, new URL("/ollama/api/chat", baseUrl).href, { authorization: `Bearer ${r.key}` }, {
    model: r.model,
    messages: [
      { role: "system", content: `${r.system}\nAnswer only with JSON: "summary", and "tips" with "title", "detail" and "savesRupees". Keep every text short.` },
      { role: "user", content: r.prompt },
    ],
    think: r.think ?? false,
    stream: false,
    format: jsonSchema(),
    options: r.think ? { num_ctx: 8192, num_predict: 2500 } : { num_ctx: 4096, num_predict: 900 },
  }, LOCAL_TIMEOUT_MS)) as { message?: { content?: string }; done_reason?: string } | null;
  if (json?.done_reason !== "stop" || !json.message?.content) throw new AiError("answer");
  return json.message.content;
}

async function askGemini(r: AiRequest, fetchFn: typeof fetch): Promise<string> {
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(r.model)}:generateContent`;
  const json = (await post(fetchFn, url, { "x-goog-api-key": r.key }, {
    systemInstruction: { parts: [{ text: r.system }] },
    contents: [{ role: "user", parts: [{ text: r.prompt }] }],
    generationConfig: { responseMimeType: "application/json", responseJsonSchema: jsonSchema(), maxOutputTokens: MAX_TOKENS },
  })) as { candidates?: { finishReason?: string; content?: { parts?: { text?: string; thought?: boolean }[] } }[] } | null;
  const candidate = json?.candidates?.[0];
  if (candidate?.finishReason !== "STOP") throw new AiError("answer");
  const text = (candidate.content?.parts ?? [])
    .filter((p) => !p.thought)
    .map((p) => p.text ?? "")
    .join("");
  if (!text) throw new AiError("answer");
  return text;
}
