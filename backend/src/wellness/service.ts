import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { EventPublisher } from "../realtime/events.js";

/** Limits (also CHECK constraints in SQL). */
export const WATER_GOAL_MAX = 20;
export const MEDICINE_TEXT_MAX = 60;
export const MEDICINE_TIMES_MAX = 8;
/** At most this many medicines per user and glasses per user and day, so one account cannot fill the database. */
export const MEDICINES_PER_USER_MAX = 30;
export const DRINKS_PER_DAY_MAX = 60;
export const ALARM_LABEL_MAX = 40;
export const ALARMS_PER_USER_MAX = 30;

const DAY_MS = 24 * 60 * 60 * 1000;

export type DoseStatus = "taken" | "skipped";

export interface WaterPlanInput {
  enabled: boolean;
  goal: number;
  startMinute: number;
  endMinute: number;
  intervalMinutes: number;
}
export interface MedicineInput {
  name: string;
  dose: string;
  times: number[];
}
export interface WaterView extends WaterPlanInput {
  drinks: { id: string; at: string }[];
}
export interface MedicineView extends MedicineInput {
  id: string;
  doses: { minute: number; status: DoseStatus; at: string }[];
}
/** A clock alarm (D-38): it rings on its user's phone; others only see it. */
export interface AlarmInput {
  minute: number;
  /** One bit for each weekday it rings, Monday 1 to Sunday 64; 0 rings once. */
  days: number;
  label: string;
  enabled: boolean;
  sound: "nature" | "ringtone";
  /** What the user must do to stop it. */
  task: "shake" | "sums";
  snoozeMinutes: number;
}
export interface AlarmView extends AlarmInput {
  id: string;
}
export interface PersonWellness {
  /** The signed-in user; otherwise someone they are connected with, whose reminders they can only look at. */
  mine: boolean;
  username: string;
  nickname: string | null;
  avatar: string | null;
  water: WaterView;
  medicines: MedicineView[];
  alarms: AlarmView[];
}

/** What a user who never set the water reminder up sees. */
export const DEFAULT_WATER: WaterPlanInput = { enabled: false, goal: 8, startMinute: 8 * 60, endMinute: 22 * 60, intervalMinutes: 120 };

/**
 * Daily water and medicine reminders (D-37, owner 2026-12-22). The phone rings the reminders by itself; the server keeps
 * the plan and what was drunk or taken so the people a user is connected with can see it (owner's choice). Only the user
 * changes their own. Medicine names are never logged, and nothing here gives medical advice.
 */
export class WellnessService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly events: EventPublisher | null = null,
    private readonly now: () => Date = () => new Date(),
  ) {}

  /** A calendar day of the user's own clock: at most a day away from the server's (UTC) in any time zone. */
  private day(value: string): Date {
    const d = new Date(`${value}T00:00:00.000Z`);
    if (Number.isNaN(d.getTime()) || d.toISOString().slice(0, 10) !== value) throw appError(400, "VALIDATION_FAILED");
    const noon = d.getTime() + DAY_MS / 2;
    if (Math.abs(noon - this.now().getTime()) > 2 * DAY_MS) throw appError(400, "VALIDATION_FAILED");
    return d;
  }

  private async people(userId: string): Promise<{ ids: string[]; nicknames: Map<string, string> }> {
    const connections = await this.prisma.connection.findMany({
      where: { OR: [{ userAId: userId }, { userBId: userId }] },
      select: { userAId: true, userBId: true, nicknames: { where: { userId }, select: { nickname: true } } },
    });
    const ids = [userId];
    const nicknames = new Map<string, string>();
    for (const c of connections) {
      const peer = c.userAId === userId ? c.userBId : c.userAId;
      ids.push(peer);
      const nickname = c.nicknames[0]?.nickname;
      if (nickname) nicknames.set(peer, nickname);
    }
    return { ids, nicknames };
  }

  /** Tells the open apps of everyone who can see [userId]'s reminders to read them again. */
  private changed(userId: string) {
    if (!this.events) return;
    const events = this.events;
    void this.people(userId)
      .then((p) => events.publish(p.ids, { type: "wellness.changed" }))
      .catch(() => undefined);
  }

  /** The user's own reminders first, then those of the people they are connected with, on [day]. */
  async list(userId: string, day: string): Promise<PersonWellness[]> {
    const date = this.day(day);
    const { ids, nicknames } = await this.people(userId);
    const users = await this.prisma.user.findMany({
      where: { id: { in: ids } },
      select: {
        id: true,
        username: true,
        avatar: true,
        waterPlan: true,
        waterDrinks: { where: { day: date }, orderBy: { createdAt: "asc" }, select: { id: true, createdAt: true } },
        medicines: {
          orderBy: { createdAt: "asc" },
          select: { id: true, name: true, dose: true, times: true, doses: { where: { day: date }, orderBy: { minute: "asc" } } },
        },
        clockAlarms: {
          orderBy: [{ minute: "asc" }, { createdAt: "asc" }],
          select: { id: true, minute: true, days: true, label: true, enabled: true, sound: true, task: true, snoozeMinutes: true },
        },
      },
    });
    return users
      .sort((a, b) => ids.indexOf(a.id) - ids.indexOf(b.id))
      .map((u) => {
        const plan = u.waterPlan ?? DEFAULT_WATER;
        return {
          mine: u.id === userId,
          username: u.username,
          nickname: nicknames.get(u.id) ?? null,
          avatar: u.avatar,
          water: {
            enabled: plan.enabled,
            goal: plan.goal,
            startMinute: plan.startMinute,
            endMinute: plan.endMinute,
            intervalMinutes: plan.intervalMinutes,
            drinks: u.waterDrinks.map((d) => ({ id: d.id, at: d.createdAt.toISOString() })),
          },
          medicines: u.medicines.map((m) => ({
            id: m.id,
            name: m.name,
            dose: m.dose,
            times: m.times,
            doses: m.doses.map((d) => ({ minute: d.minute, status: d.status as DoseStatus, at: d.createdAt.toISOString() })),
          })),
          alarms: u.clockAlarms.map((a) => ({ ...a, sound: a.sound as AlarmInput["sound"], task: a.task as AlarmInput["task"] })),
        };
      });
  }

  async setWaterPlan(userId: string, input: WaterPlanInput): Promise<void> {
    if (input.startMinute >= input.endMinute) throw appError(400, "VALIDATION_FAILED");
    await this.prisma.waterPlan.upsert({ where: { userId }, create: { userId, ...input }, update: input });
    this.changed(userId);
  }

  /** One glass; the phone chose [id], so sending it again (after a lost answer) counts once. */
  async drink(userId: string, id: string, day: string): Promise<void> {
    const date = this.day(day);
    const count = await this.prisma.waterDrink.count({ where: { userId, day: date, id: { not: id } } });
    if (count >= DRINKS_PER_DAY_MAX) throw appError(409, "CONFLICT");
    await this.prisma.waterDrink.createMany({ data: [{ id, userId, day: date }], skipDuplicates: true });
    this.changed(userId);
  }

  async undoDrink(userId: string, id: string): Promise<void> {
    await this.prisma.waterDrink.deleteMany({ where: { id, userId } });
    this.changed(userId);
  }

  /** Adds the medicine [id] (chosen by the phone) or changes it. */
  async saveMedicine(userId: string, id: string, input: MedicineInput): Promise<void> {
    const data = { name: input.name.trim(), dose: input.dose.trim(), times: [...new Set(input.times)].sort((a, b) => a - b) };
    const existing = await this.prisma.medicine.findUnique({ where: { id }, select: { userId: true } });
    if (existing) {
      if (existing.userId !== userId) throw appError(404, "NOT_FOUND");
      await this.prisma.medicine.update({ where: { id }, data });
    } else {
      if ((await this.prisma.medicine.count({ where: { userId } })) >= MEDICINES_PER_USER_MAX) throw appError(409, "CONFLICT");
      await this.prisma.medicine.create({ data: { id, userId, ...data } });
    }
    this.changed(userId);
  }

  async removeMedicine(userId: string, id: string): Promise<void> {
    await this.prisma.medicine.deleteMany({ where: { id, userId } });
    this.changed(userId);
  }

  /** Adds the alarm [id] (chosen by the phone) or changes it. */
  async saveAlarm(userId: string, id: string, input: AlarmInput): Promise<void> {
    const data = { ...input, label: input.label.trim() };
    const existing = await this.prisma.clockAlarm.findUnique({ where: { id }, select: { userId: true } });
    if (existing) {
      if (existing.userId !== userId) throw appError(404, "NOT_FOUND");
      await this.prisma.clockAlarm.update({ where: { id }, data });
    } else {
      if ((await this.prisma.clockAlarm.count({ where: { userId } })) >= ALARMS_PER_USER_MAX) throw appError(409, "CONFLICT");
      await this.prisma.clockAlarm.create({ data: { id, userId, ...data } });
    }
    this.changed(userId);
  }

  async removeAlarm(userId: string, id: string): Promise<void> {
    await this.prisma.clockAlarm.deleteMany({ where: { id, userId } });
    this.changed(userId);
  }

  async setDose(userId: string, medicineId: string, day: string, minute: number, status: DoseStatus | null): Promise<void> {
    const date = this.day(day);
    const own = await this.prisma.medicine.count({ where: { id: medicineId, userId } });
    if (own === 0) throw appError(404, "NOT_FOUND");
    if (status === null) {
      await this.prisma.medicineDose.deleteMany({ where: { medicineId, day: date, minute } });
    } else {
      await this.prisma.medicineDose.upsert({
        where: { medicineId_day_minute: { medicineId, day: date, minute } },
        create: { medicineId, day: date, minute, status },
        update: { status },
      });
    }
    this.changed(userId);
  }
}
