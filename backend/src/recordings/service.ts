import { createReadStream, createWriteStream } from "node:fs";
import { mkdir, rm } from "node:fs/promises";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import type { Readable } from "node:stream";
import type { PrismaClient } from "../generated/prisma/client.js";
import { AppError, appError } from "../errors.js";

/**
 * Call recording (owner 2026-12-02, PROVISIONAL / testing — D-33). Audio of an in-app voice or video call,
 * uploaded by a participant whose phone recorded it with both people shown a "Recording" banner (consent is
 * enforced in the app). Kept 7 days, then the file and row are deleted. Audio lives on disk only, never in the
 * database or backups. The walkie-talkie is never recorded (D-26). Everything here is easy to remove: one table,
 * one directory, one route, one admin page.
 */
export const RECORDING_POLICY = {
  lifetimeMs: 7 * 24 * 60 * 60 * 1000,
  maxBytes: 60 * 1024 * 1024, // ~60 MB: plenty for compressed audio of a long call
  drainFactor: 2,
};

export type RecordingKind = "voice" | "video";

export interface RecordingRow {
  id: string;
  kind: RecordingKind;
  sizeBytes: number;
  durationSec: number | null;
  createdAt: Date;
  uploader: { id: string; username: string };
  peer: { id: string; username: string };
}

export class RecordingService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly dir: string | null,
    private readonly now: () => Date = () => new Date(),
  ) {}

  private requireDir(): string {
    if (!this.dir) throw appError(503, "RECORDINGS_UNAVAILABLE");
    return this.dir;
  }

  private file(id: string): string {
    return join(this.requireDir(), `${id}.m4a`);
  }

  /** Stores an audio recording that [uploaderUserId] made of call [callId] they took part in. */
  async store(uploaderUserId: string, callId: string, body: Readable, durationSec: number | null): Promise<{ id: string }> {
    const dir = this.requireDir();
    const call = await this.prisma.call.findUnique({ where: { id: callId } });
    if (!call || (call.callerUserId !== uploaderUserId && call.calleeUserId !== uploaderUserId)) {
      body.resume();
      throw appError(404, "NOT_FOUND");
    }
    if (call.kind === "talk") {
      // The walkie-talkie is never recorded (D-26).
      body.resume();
      throw appError(409, "NOT_RECORDABLE");
    }
    const peerUserId = call.callerUserId === uploaderUserId ? call.calleeUserId : call.callerUserId;
    const id = randomUUID();
    const path = join(dir, `${id}.m4a`);
    let head = Buffer.alloc(0);
    try {
      await mkdir(dir, { recursive: true });
      const size = await saveUpload(body, path, RECORDING_POLICY.maxBytes, (chunk) => {
        if (head.length < 12) head = Buffer.concat([head, chunk.subarray(0, 12 - head.length)]);
      });
      if (size > RECORDING_POLICY.maxBytes) throw new AppError(413, "PAYLOAD_TOO_LARGE", "The recording is too large.");
      // An MP4/M4A container has "ftyp" at byte 4.
      if (size < 256 || head.subarray(4, 8).toString("latin1") !== "ftyp") {
        throw new AppError(400, "VALIDATION_FAILED", "That is not an audio recording.");
      }
      await this.prisma.callRecording.create({
        data: { id, callId, uploaderUserId, peerUserId, kind: call.kind === "video" ? "video" : "voice", sizeBytes: size, durationSec, createdAt: this.now() },
      });
      return { id };
    } catch (err) {
      await rm(path, { force: true }).catch(() => undefined);
      const code = (err as { code?: string }).code;
      if (code === "EACCES" || code === "EPERM" || code === "EROFS" || code === "ENOSPC") throw appError(503, "RECORDINGS_UNAVAILABLE");
      throw err;
    }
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
      id: r.id, kind: r.kind as RecordingKind, sizeBytes: r.sizeBytes, durationSec: r.durationSec, createdAt: r.createdAt,
      uploader: r.uploader, peer: r.peer,
    }));
  }

  /** The audio file for the admin to stream/download; null if it is gone. */
  async open(id: string): Promise<{ stream: Readable; sizeBytes: number } | null> {
    if (!this.dir) return null;
    const row = await this.prisma.callRecording.findUnique({ where: { id } });
    if (!row) return null;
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

/** Streams an upload to disk with the same bounded drain as snaps (audit 2026-11-21, L-1). */
function saveUpload(body: Readable, path: string, max: number, onKept: (chunk: Buffer) => void): Promise<number> {
  return new Promise((resolve, reject) => {
    const out = createWriteStream(path, { mode: 0o600 });
    let size = 0;
    let settled = false;
    const finish = (err?: unknown) => {
      if (settled) return;
      settled = true;
      if (err) reject(err instanceof Error ? err : new Error(String(err)));
      else resolve(size);
    };
    const onData = (chunk: Buffer) => {
      size += chunk.length;
      if (size > max * RECORDING_POLICY.drainFactor) {
        body.off("data", onData);
        body.pause();
        out.end(() => finish());
        return;
      }
      if (size > max) return;
      onKept(chunk);
      if (!out.write(chunk)) {
        body.pause();
        out.once("drain", () => body.resume());
      }
    };
    out.on("error", finish);
    body.on("error", finish);
    body.on("data", onData);
    body.on("end", () => out.end(() => finish()));
  });
}
