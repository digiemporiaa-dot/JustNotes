import { afterEach, expect, it, vi } from "vitest";
import { LiveKitGateway } from "../src/calls/media.js";

afterEach(() => vi.unstubAllGlobals());

it("asks LiveKit for a small picture buffer in video calls only", async () => {
  const bodies: Record<string, unknown>[] = [];
  vi.stubGlobal("fetch", async (_url: unknown, init: { body: string }) => {
    bodies.push(JSON.parse(init.body) as Record<string, unknown>);
    return new Response("{}", { status: 200, headers: { "content-type": "application/json" } });
  });
  const gateway = new LiveKitGateway("wss://rtc.example.test", "http://127.0.0.1:1", "key", "a-secret-of-at-least-32-characters-x");
  await gateway.createRoom("call_1", 60, true);
  await gateway.createRoom("call_2", 60);
  expect(bodies[0]).toMatchObject({ name: "call_1", maxParticipants: 2, minPlayoutDelay: 100, maxPlayoutDelay: 200 });
  expect(bodies[1]).toMatchObject({ name: "call_2", maxParticipants: 2 });
  expect(bodies[1]!["minPlayoutDelay"] ?? 0).toBe(0);
  expect(bodies[1]!["maxPlayoutDelay"] ?? 0).toBe(0);
});
