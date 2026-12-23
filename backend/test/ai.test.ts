import { describe, expect, it } from "vitest";
import { AiError, createAiClient, type AiProviderName } from "../src/ai/client.js";
import { financePrompt } from "../src/finance/service.js";
import { score } from "../src/finance/score.js";

const tips = { summary: "Theek hai.", tips: [{ title: "Bahar khana", detail: "Hafte mein ek baar.", savesRupees: 1500 }] };
const answers: Record<AiProviderName, unknown> = {
  claude: { id: "msg_1", type: "message", role: "assistant", model: "m", stop_reason: "end_turn", stop_sequence: null, usage: { input_tokens: 1, output_tokens: 1 }, content: [{ type: "text", text: JSON.stringify(tips), citations: null }] },
  openai: { status: "completed", output: [{ type: "reasoning" }, { type: "message", content: [{ type: "output_text", text: JSON.stringify(tips) }] }] },
  gemini: { candidates: [{ finishReason: "STOP", content: { parts: [{ text: "thinking", thought: true }, { text: JSON.stringify(tips) }] } }] },
  local: { message: { role: "assistant", content: JSON.stringify(tips) }, done: true, done_reason: "stop" },
};
const models: Record<AiProviderName, string> = { claude: "claude-opus-5-6", openai: "gpt-6.1-terra", gemini: "gemini-3.8-flash", local: "qwen3-fast:latest" };

function fake(status: number, body: unknown) {
  const seen: { url: string; headers: Headers; body: Record<string, unknown> }[] = [];
  const fetchFn = (async (url: string | URL | Request, init?: RequestInit) => {
    seen.push({ url: String(url), headers: new Headers(init?.headers), body: JSON.parse(String(init?.body)) });
    // The SDK must not wait between its tries.
    return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json", "retry-after-ms": "1" } });
  }) as typeof fetch;
  return { seen, ask: (provider: AiProviderName, model = models[provider]) => createAiClient(fetchFn, "https://ai.example.test")({ provider, model, key: "test-key-0123456789", system: "SYS", prompt: "PROMPT" }) };
}

describe("AI companies", () => {
  it("asks each one in its own format and reads the same answer", async () => {
    const claude = fake(200, answers.claude);
    expect(await claude.ask("claude")).toEqual(tips);
    expect(claude.seen[0]!.url).toMatch(/^https:\/\/api\.anthropic\.com\/v1\/messages/);
    expect(claude.seen[0]!.headers.get("authorization")).toBe("Bearer test-key-0123456789");
    expect(claude.seen[0]!.headers.get("anthropic-beta")).toContain("server-side-fallback-2026-07-01");
    expect(claude.seen[0]!.body).toMatchObject({ model: "claude-opus-5-6", system: "SYS", fallbacks: "default", messages: [{ role: "user", content: "PROMPT" }], output_config: { effort: "medium", format: { type: "json_schema" } } });

    const haiku = fake(200, answers.claude);
    await haiku.ask("claude", "claude-haiku-5-5");
    expect(haiku.seen[0]!.body).not.toHaveProperty("fallbacks");

    const openai = fake(200, answers.openai);
    expect(await openai.ask("openai")).toEqual(tips);
    expect(openai.seen[0]!.url).toBe("https://api.openai.com/v1/responses");
    expect(openai.seen[0]!.headers.get("authorization")).toBe("Bearer test-key-0123456789");
    expect(openai.seen[0]!.body).toMatchObject({ instructions: "SYS", input: "PROMPT", store: false, text: { format: { type: "json_schema", strict: true, schema: { type: "object", additionalProperties: false, required: ["summary", "tips"] } } } });

    const gemini = fake(200, answers.gemini);
    expect(await gemini.ask("gemini")).toEqual(tips);
    expect(gemini.seen[0]!.url).toBe("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent");
    expect(gemini.seen[0]!.headers.get("x-goog-api-key")).toBe("test-key-0123456789");
    expect(gemini.seen[0]!.body).toMatchObject({ systemInstruction: { parts: [{ text: "SYS" }] }, generationConfig: { responseMimeType: "application/json" } });

    const local = fake(200, answers.local);
    expect(await local.ask("local")).toEqual(tips);
    expect(local.seen.map((s) => s.url)).toEqual(["https://ai.example.test/ollama/api/chat"]);
    expect(local.seen[0]!.headers.get("authorization")).toBe("Bearer test-key-0123456789");
    expect(local.seen[0]!.body).toMatchObject({ model: "qwen3-fast:latest", think: false, stream: false, format: { type: "object", required: ["summary", "tips"] } });
    expect(JSON.stringify(local.seen[0]!.body.messages)).toMatch(/SYS.*PROMPT/);
  });

  it("lets the local AI think first when asked to, with room for it", async () => {
    const seen: Record<string, unknown>[] = [];
    const fetchFn = (async (_: unknown, init?: RequestInit) => {
      seen.push(JSON.parse(String(init?.body)));
      return Response.json({ message: { content: JSON.stringify(tips), thinking: "Pehle sochta hoon" }, done_reason: "stop" });
    }) as typeof fetch;
    const ask = createAiClient(fetchFn, "https://ai.example.test");
    const request = { provider: "local" as const, model: "m", key: "k", system: "S", prompt: "P" };
    expect(await ask({ ...request, think: true })).toEqual(tips);
    await ask(request);
    expect(seen).toMatchObject([{ think: true, options: { num_ctx: 8192, num_predict: 2500 } }, { think: false, options: { num_ctx: 4096, num_predict: 900 } }]);
  });

  it("tells failures apart without repeating the key or the question", async () => {
    const reason = async (provider: AiProviderName, status: number, body: unknown) => {
      const err: unknown = await fake(status, body).ask(provider).then(() => null, (e: unknown) => e);
      expect(err).toBeInstanceOf(AiError);
      expect(JSON.stringify(err) + String(err)).not.toMatch(/test-key|PROMPT/);
      return (err as AiError).reason;
    };
    const error = { type: "error", error: { type: "x", message: "test-key-0123456789 PROMPT" } };
    for (const p of ["claude", "openai", "local"] as const) expect(await reason(p, 401, error)).toBe("key");
    expect(await reason("gemini", 400, { error: { details: [{ reason: "API_KEY_INVALID" }] } })).toBe("key");
    for (const p of ["claude", "openai", "gemini", "local"] as const) {
      expect(await reason(p, 404, error)).toBe("model");
      expect(await reason(p, 429, error)).toBe("limit");
      expect(await reason(p, 400, error)).toBe("other");
      expect(await reason(p, 503, error)).toBe("other");
    }
    expect(await reason("claude", 200, { ...(answers.claude as object), stop_reason: "refusal", content: [] })).toBe("answer");
    expect(await reason("claude", 200, { ...(answers.claude as object), content: [{ type: "text", text: "{\"summary\":" }] })).toBe("answer");
    expect(await reason("openai", 200, { status: "incomplete", output: [] })).toBe("answer");
    expect(await reason("gemini", 200, { candidates: [{ finishReason: "SAFETY" }] })).toBe("answer");
    // Cut off before the end, or not the JSON that was asked for.
    expect(await reason("local", 200, { ...(answers.local as object), done_reason: "length" })).toBe("answer");
    expect(await reason("local", 200, { message: { content: "Namaste" }, done_reason: "stop" })).toBe("answer");
    expect(await reason("gemini", 200, { candidates: [{ finishReason: "STOP", content: { parts: [{ text: "{\"tips\":1}" }] } }] })).toBe("answer");
  });
});

describe("the short month for the local AI (D-43)", () => {
  it("has the sums by category and the largest entries, and stays small", () => {
    const entries = Array.from({ length: 500 }, (_, i) => ({ day: "2026-12-01", kind: "expense", category: i % 2 ? "food" : "travel", amount: (i + 1) * 100, note: "n".repeat(60) }));
    const month = { month: "2026-12", income: 50_000_00, expense: 125_250_00, putAside: 0 };
    const text = financePrompt([month], null, entries, "2026-12-23", 15);
    const short = JSON.parse(text);
    expect(short.byCategory).toEqual({ "expense: travel": 62_500, "expense: food": 62_750 });
    expect(short.largestEntries).toHaveLength(15);
    expect(short.largestEntries[0].rupees).toBe(500);
    expect(short).not.toHaveProperty("entries");
    expect(text.length).toBeLessThan(4000);
    expect(JSON.parse(financePrompt([month], null, entries, "2026-12-23")).entries).toHaveLength(500);
  });
});

describe("the month's score", () => {
  const month = (income: number, expense: number, putAside = 0) => ({ income, expense, putAside });
  it("is 100 for saving a third and reaching the goal, 0 for spending it all", () => {
    expect(score(month(50_000, 33_000), month(50_000, 40_000), 10_000)).toEqual({ total: 100, saving: 50, goal: 30, better: 20 });
    expect(score(month(50_000, 60_000), month(50_000, 40_000), 10_000)).toEqual({ total: 0, saving: 0, goal: 0, better: 0 });
  });
  it("counts money put aside as saved, not spent", () => {
    expect(score(month(50_000, 40_000, 10_000), null, null)).toEqual(score(month(50_000, 40_000), null, null));
  });
  it("rewards doing at least as well as last month, and is fair in a first month", () => {
    // 20 % saved: 33 of 50, the whole default goal, and the comparison.
    expect(score(month(1000, 800), month(1000, 900), null)).toEqual({ total: 83, saving: 33, goal: 30, better: 20 });
    expect(score(month(1000, 800), month(1000, 750), null)!.better).toBe(10);
    expect(score(month(1000, 800), null, null)).toEqual({ total: 79, saving: 33, goal: 30, better: null });
    expect(score(month(1000, 800), month(0, 500), null)!.better).toBeNull();
  });
  it("needs an income and stays between 0 and 100", () => {
    expect(score(month(0, 500), null, null)).toBeNull();
    for (let e = 0; e <= 3000; e += 50) for (const g of [null, 1, 500, 5000]) for (const b of [null, month(1000, 200), month(900, 2000)]) {
      const s = score(month(1000, e), b, g)!.total;
      expect(s).toBeGreaterThanOrEqual(0);
      expect(s).toBeLessThanOrEqual(100);
    }
  });
});
