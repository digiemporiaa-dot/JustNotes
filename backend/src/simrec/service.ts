import { createReadStream, createWriteStream } from "node:fs";
import { mkdir, rm, stat } from "node:fs/promises";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import type { Readable } from "node:stream";
import type { PrismaClient } from "../generated/prisma/client.js";
import { AppError, appError } from "../errors.js";

/**
 * SIM (cellular) call recording (owner 2026-12-02, PROVISIONAL / testing — D-34). The phone's own call
 * recorder (Samsung, Redmi, …) makes the audio file; the Android app uploads only the recordings of calls
 * placed from its dialpad. There is no peer app user — the other side is any phone number. Files are kept 7
 * days, then the file and row are deleted. Audio lives on disk only, never in the database or backups. Stored
 * under a `sim/` sub-folder of the recordings volume, so everything removes cleanly with call recording.
 */
export const SIM_RECORDING_POLICY = {
  lifetimeMs: 7 * 24 * 60 * 60 * 1000,
  /** A single call recording is well under this; past it the upload is refused 413. */
  maxBytes: 200 * 1024 * 1024,
  /** Past this multiple of the limit the server stops reading, so nobody can stream forever. */
  drainFactor: 1.5,
};

/** Audio container → file extension. The phone recorders write one of these. */
const AUDIO_TYPES: Record<string, string> = {
  "audio/mp4": "m4a",
  "audio/m4a": "m4a",
  "audio/aac": "aac",
  "audio/mpeg": "mp3",
  "audio/amr": "amr",
  "audio/3gpp": "3gp",
  "audio/ogg": "ogg",
  "audio/wav": "wav",
  "audio/x-wav": "wav",
};

export function simAudioExtension(contentType: string | undefined): string | null {
  if (!contentType) return null;
  return AUDIO_TYPES[contentType.split(";")[0]!.trim().toLowerCase()] ?? null;
}

export interface SimRecordingRow {
  id: string;
  phoneNumber: string;
  direction: string;
  sizeBytes: number;
  durationSec: number | null;
  startedAt: Date;
  createdAt: Date;
  uploader: { id: string; username: string };
}

export interface SimRecordingMeta {
  phoneNumber: string;
  clientRef: string;
  startedAt: Date;
  durationSec: number | null;
  contentType: string | undefined;
}

export class SimRecordingService {
  /** Audio files live under this sub-folder of the recordings volume. */
  private readonly subdir: string | null;

  constructor(
    private readonly prisma: PrismaClient,
    recordingsDir: string | null,
    private readonly now: () => Date = () => new Date(),
  ) {
    this.subdir = recordingsDir ? join(recordingsDir, "sim") : null;
  }

  get enabled(): boolean {
    return this.subdir !== null;
  }

  private requireDir(): string {
    if (!this.subdir) throw appError(503, "SIM_RECORDINGS_UNAVAILABLE");
    return this.subdir;
  }

  private file(id: string, ext: string): string {
    return join(this.requireDir(), `${id}.${ext}`);
  }

  /** Stores one SIM call recording uploaded by the app. A repeat of the same clientRef is a no-op. */
  async store(userId: string, meta: SimRecordingMeta, body: Readable): Promise<{ id: string }> {
    const dir = this.requireDir();
    const ext = simAudioExtension(meta.contentType);
    if (!ext) {
      body.resume();
      throw appError(415, "UNSUPPORTED_MEDIA_TYPE");
    }
    // One recording per (uploader, call): a retried upload returns the existing row without storing again.
    const existing = await this.prisma.simCallRecording.findUnique({
      where: { uploaderUserId_clientRef: { uploaderUserId: userId, clientRef: meta.clientRef } },
    });
    if (existing) {
      body.resume();
      return { id: existing.id };
    }

    const id = randomUUID();
    const path = this.file(id, ext);
    try {
      await mkdir(dir, { recursive: true });
      const size = await saveUpload(body, path, SIM_RECORDING_POLICY.maxBytes, SIM_RECORDING_POLICY.drainFactor);
      if (size > SIM_RECORDING_POLICY.maxBytes) throw new AppError(413, "PAYLOAD_TOO_LARGE", "The recording is too large.");
      if (size < 128) throw new AppError(400, "VALIDATION_FAILED", "The recording is empty.");
      await this.prisma.simCallRecording.create({
        data: {
          id,
          uploaderUserId: userId,
          phoneNumber: meta.phoneNumber,
          direction: "outgoing",
          clientRef: meta.clientRef,
          startedAt: meta.startedAt,
          durationSec: meta.durationSec,
          sizeBytes: size,
          createdAt: this.now(),
        },
      });
    } catch (err) {
      await rm(path, { force: true }).catch(() => undefined);
      // A unique-violation means two uploads of the same call raced; treat it as the no-op it is.
      if ((err as { code?: string }).code === "P2002") {
        const row = await this.prisma.simCallRecording.findUnique({
          where: { uploaderUserId_clientRef: { uploaderUserId: userId, clientRef: meta.clientRef } },
        });
        if (row) return { id: row.id };
      }
      const code = (err as { code?: string }).code;
      if (code === "EACCES" || code === "EPERM" || code === "EROFS" || code === "ENOSPC") throw appError(503, "SIM_RECORDINGS_UNAVAILABLE");
      throw err;
    }
    return { id };
  }

  /** Recordings from the last 7 days, newest first (Admin Console). */
  async recent(): Promise<SimRecordingRow[]> {
    const rows = await this.prisma.simCallRecording.findMany({
      where: { createdAt: { gt: new Date(this.now().getTime() - SIM_RECORDING_POLICY.lifetimeMs) } },
      orderBy: { createdAt: "desc" },
      take: 200,
      include: { uploader: { select: { id: true, username: true } } },
    });
    return rows.map((r) => ({
      id: r.id,
      phoneNumber: r.phoneNumber,
      direction: r.direction,
      sizeBytes: r.sizeBytes,
      durationSec: r.durationSec,
      startedAt: r.startedAt,
      createdAt: r.createdAt,
      uploader: r.uploader,
    }));
  }

  /** The audio file for the admin to stream/download; null if it is gone. */
  async open(id: string): Promise<{ stream: Readable; sizeBytes: number; contentType: string } | null> {
    if (!this.subdir) return null;
    const row = await this.prisma.simCallRecording.findUnique({ where: { id } });
    if (!row) return null;
    for (const ext of new Set(Object.values(AUDIO_TYPES))) {
      const path = this.file(id, ext);
      try {
        const info = await stat(path);
        const contentType = Object.keys(AUDIO_TYPES).find((t) => AUDIO_TYPES[t] === ext) ?? "application/octet-stream";
        return { stream: createReadStream(path), sizeBytes: info.size, contentType };
      } catch {
        /* try the next extension */
      }
    }
    return null;
  }

  /** Deletes recordings and their files older than 7 days. Run hourly. */
  async sweep(): Promise<number> {
    if (!this.subdir) return 0;
    const old = await this.prisma.simCallRecording.findMany({
      where: { createdAt: { lt: new Date(this.now().getTime() - SIM_RECORDING_POLICY.lifetimeMs) } },
      select: { id: true },
    });
    for (const r of old) {
      for (const ext of new Set(Object.values(AUDIO_TYPES))) await rm(this.file(r.id, ext), { force: true }).catch(() => undefined);
      await this.prisma.simCallRecording.delete({ where: { id: r.id } }).catch(() => undefined);
    }
    return old.length;
  }
}

/**
 * Writes [body] to [path] (mode 0600), at most [max] bytes, and returns how many bytes the client sent. Past
 * [max] the rest is read and dropped (a clean 413, not a cut connection); past [drainFactor] times [max]
 * reading stops, so nobody can keep the server busy forever. Mirrors the snap upload (src/snaps/service.ts).
 */
function saveUpload(body: Readable, path: string, max: number, drainFactor: number): Promise<number> {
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
      if (size > max * drainFactor) {
        body.off("data", onData);
        body.pause();
        out.end(() => finish());
        return;
      }
      if (size > max) return;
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
