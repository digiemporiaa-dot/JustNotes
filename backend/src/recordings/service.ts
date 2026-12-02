import { createReadStream } from "node:fs";
import { mkdir, rm, stat } from "node:fs/promises";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import type { Readable } from "node:stream";
import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { MediaGateway, MediaWebhookEvent } from "../calls/media.js";
import type { EventPublisher } from "../realtime/events.js";

/**
 * Call recording (owner 2026-12-02, PROVISIONAL / testing — D-33, Option 2: server-side LiveKit Egress).
 * A participant presses Record; the backend starts an audio-only room-composite egress that writes an OGG file
 * to the shared recordings volume, and both phones show a "Recording" banner (consent). Stop (or the call
 * ending) stops the egress; the egress_ended webhook finalises the row with the file's size and length. Kept
 * 7 days, then the file and row are deleted. Audio lives on disk only, never in the database or backups. The
 * walkie-talkie is never recorded (D-26). Everything here removes cleanly (one table, one directory, egress).
 */
export const RECORDING_POLICY = {
  lifetimeMs: 7 * 24 * 60 * 60 * 1000,
};

export type RecordingStatus = "recording" | "ready" | "failed";

export interface RecordingRow {
  id: string;
  kind: "voice" | "video";
  status: RecordingStatus;
  sizeBytes: number;
  durationSec: number | null;
  createdAt: Date;
  uploader: { id: string; username: string };
  peer: { id: string; username: string };
}

const LIVE_CALL = ["ringing", "accepted", "active"];

export class RecordingService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly dir: string | null,
    private readonly media: MediaGateway | null = null,
    private readonly events: EventPublisher | null = null,
    private readonly now: () => Date = () => new Date(),
  ) {}

  private requireReady(): { dir: string; media: MediaGateway } {
    if (!this.dir || !this.media?.startAudioEgress) throw appError(503, "RECORDINGS_UNAVAILABLE");
    return { dir: this.dir, media: this.media };
  }

  private file(id: string): string {
    if (!this.dir) throw appError(503, "RECORDINGS_UNAVAILABLE");
    return join(this.dir, `${id}.ogg`);
  }

  /** A participant starts recording the call's audio. Both phones are told to show the banner. */
  async start(userId: string, callId: string): Promise<{ id: string }> {
    const { dir, media } = this.requireReady();
    const call = await this.prisma.call.findUnique({ where: { id: callId } });
    if (!call || (call.callerUserId !== userId && call.calleeUserId !== userId)) throw appError(404, "NOT_FOUND");
    if (call.kind === "talk") throw appError(409, "NOT_RECORDABLE"); // the walkie-talkie is never recorded (D-26)
    if (!LIVE_CALL.includes(call.status)) throw appError(409, "NOT_RECORDABLE");
    const already = await this.prisma.callRecording.findFirst({ where: { callId, status: "recording" } });
    if (already) return { id: already.id }; // one recording at a time; a repeat press is a no-op

    const id = randomUUID();
    const peerUserId = call.callerUserId === userId ? call.calleeUserId : call.callerUserId;
    await mkdir(dir, { recursive: true });
    const egressId = await media.startAudioEgress!(call.livekitRoom, this.file(id));
    await this.prisma.callRecording.create({
      data: { id, callId, egressId, uploaderUserId: userId, peerUserId, kind: call.kind === "video" ? "video" : "voice", status: "recording", createdAt: this.now() },
    });
    this.events?.publish([call.callerUserId, call.calleeUserId], { type: "recording.changed", callId, on: true });
    return { id };
  }

  /** A participant stops recording (or the call ends). The webhook finalises the file. */
  async stop(userId: string, callId: string): Promise<void> {
    const call = await this.prisma.call.findUnique({ where: { id: callId } });
    if (!call || (call.callerUserId !== userId && call.calleeUserId !== userId)) throw appError(404, "NOT_FOUND");
    await this.stopActive(callId);
  }

  /** Stops any running recording for a call (used by stop() and when a call ends). Best effort. */
  async stopActive(callId: string): Promise<void> {
    const row = await this.prisma.callRecording.findFirst({ where: { callId, status: "recording" } });
    if (!row?.egressId) return;
    try {
      await this.media?.stopEgress?.(row.egressId);
    } catch {
      // The egress may already be ending; the webhook still finalises the row.
    }
    const call = await this.prisma.call.findUnique({ where: { id: callId }, select: { callerUserId: true, calleeUserId: true } });
    if (call) this.events?.publish([call.callerUserId, call.calleeUserId], { type: "recording.changed", callId, on: false });
  }

  /** egress_ended / egress_updated webhook: mark the row ready (with size and length) or failed. */
  async finalizeFromEgress(e: MediaWebhookEvent): Promise<void> {
    if (!e.egressId || !e.egressDone) return;
    const row = await this.prisma.callRecording.findUnique({ where: { egressId: e.egressId } });
    if (!row || row.status !== "recording") return;
    if (e.egressDone === "failed") {
      await this.prisma.callRecording.update({ where: { id: row.id }, data: { status: "failed" } });
      await rm(this.file(row.id), { force: true }).catch(() => undefined);
      return;
    }
    // Prefer the size the file actually has on the shared volume; fall back to the egress report.
    let size = e.egressSizeBytes ?? 0;
    try {
      size = (await stat(this.file(row.id))).size;
    } catch {
      /* use the reported size */
    }
    await this.prisma.callRecording.update({
      where: { id: row.id },
      data: { status: "ready", sizeBytes: size, durationSec: e.egressDurationSec ?? null },
    });
  }

  /** Recordings from the last 7 days, newest first (Admin Console). */
  async recent(): Promise<RecordingRow[]> {
    const rows = await this.prisma.callRecording.findMany({
      where: { createdAt: { gt: new Date(this.now().getTime() - RECORDING_POLICY.lifetimeMs) } },
      orderBy: { createdAt: "desc" },
      take: 200,
      include: { uploader: { select: { id: true, username: true } }, peer: { select: { id: true, username: true } } },
    });
    return rows.map((r) => ({
      id: r.id, kind: r.kind as "voice" | "video", status: r.status as RecordingStatus, sizeBytes: r.sizeBytes,
      durationSec: r.durationSec, createdAt: r.createdAt, uploader: r.uploader, peer: r.peer,
    }));
  }

  /** The audio file for the admin to stream/download; null if it is gone or not ready. */
  async open(id: string): Promise<{ stream: Readable; sizeBytes: number } | null> {
    if (!this.dir) return null;
    const row = await this.prisma.callRecording.findUnique({ where: { id } });
    if (!row || row.status !== "ready") return null;
    try {
      return { stream: createReadStream(this.file(id)), sizeBytes: row.sizeBytes };
    } catch {
      return null;
    }
  }

  /** Deletes recordings older than 7 days (file + row). */
  async sweep(): Promise<number> {
    if (!this.dir) return 0;
    const old = await this.prisma.callRecording.findMany({
      where: { createdAt: { lt: new Date(this.now().getTime() - RECORDING_POLICY.lifetimeMs) } },
      select: { id: true },
    });
    for (const r of old) {
      await this.prisma.callRecording.deleteMany({ where: { id: r.id } });
      await rm(this.file(r.id), { force: true });
    }
    return old.length;
  }
}
