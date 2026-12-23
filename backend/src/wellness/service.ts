import type { PrismaClient } from "../generated/prisma/client.js";
import { appError } from "../errors.js";
import type { PushService } from "../push/service.js";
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

/** A reminder must still reach a phone that was off for a while. */
const PUSH_TTL_SECONDS = 7 * 24 * 60 * 60;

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
/** The connected person who set a reminder for someone else (D-40). */
export interface Giver {
  username: string;
  /** The reader's own name for them. */
  nickname: string | null;
}
/** Water reminders set for the user by someone else; always on until one of the two removes them. */
export type GivenWaterInput = Omit<WaterPlanInput, "enabled">;
export interface GivenWaterView extends GivenWaterInput {
  setBy: Giver;
}
export interface MedicineView extends MedicineInput {
  id: string;
  /** Null: the user's own. In someone else's list it can only be the reader. */
  setBy: Giver | null;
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
  /** The user's own list: all that others set for them; someone else's: only what the reader set. */
  givenWater: GivenWaterView[];
  medicines: MedicineView[];
  alarms: AlarmView[];
}

function clean(input: MedicineInput): MedicineInput {
  return { name: input.name.trim(), dose: input.dose.trim(), times: [...new Set(input.times)].sort((a, b) => a - b) };
}

/** What a user who never set the water reminder up sees. */
export const DEFAULT_WATER: WaterPlanInput = { enabled: false, goal: 8, startMinute: 8 * 60, endMinute: 22 * 60, intervalMinutes: 120 };

/**
 * Daily water and medicine reminders (D-37, owner 2026-12-22). The phone rings the reminders by itself; the server keeps
 * the plan and what was drunk or taken so the people a user is connected with can see it (owner's choice). Only the user
 * changes their own. Since D-40 (owner 2026-12-23) a connected person can also set reminders for the user: only the two of
 * them see those, the giver changes them, and either removes them. Medicine names are never logged, and nothing here gives medical advice.
 */
export class WellnessService {
  constructor(
    private readonly prisma: PrismaClient,
    private readonly events: EventPublisher | null = null,
    private readonly now: () => Date = () => new Date(),
    private readonly push: Pick<PushService, "notifyUser"> | null = null,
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

  /** The connected person called [username]; 404 for anyone else, also when they exist. */
  private async peer(userId: string, username: string): Promise<string> {
    const { ids } = await this.people(userId);
    const u = await this.prisma.user.findUnique({ where: { username }, select: { id: true } });
    if (!u || u.id === userId || !ids.includes(u.id)) throw appError(404, "NOT_FOUND");
    return u.id;
  }

  /** What is set for [userId] by someone else changed: their phone must read it to ring it, also with the app closed. */
  private given(userId: string) {
    this.changed(userId);
    void this.push?.notifyUser(userId, { t: "wellness" }, { highPriority: true, ttlSeconds: PUSH_TTL_SECONDS }).catch(() => undefined);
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
        givenWaterPlans: {
          where: { setById: { in: ids }, OR: [{ userId }, { setById: userId }] },
          orderBy: { setById: "asc" },
          select: { goal: true, startMinute: true, endMinute: true, intervalMinutes: true, setBy: { select: { id: true, username: true } } },
        },
        medicines: {
          // What someone else set is between the two of them.
          where: { OR: [{ setById: null }, { userId, setById: { in: ids } }, { setById: userId }] },
          orderBy: { createdAt: "asc" },
          select: { id: true, name: true, dose: true, times: true, setBy: { select: { id: true, username: true } }, doses: { where: { day: date }, orderBy: { minute: "asc" } } },
        },
        clockAlarms: {
          orderBy: [{ minute: "asc" }, { createdAt: "asc" }],
          select: { id: true, minute: true, days: true, label: true, enabled: true, sound: true, task: true, snoozeMinutes: true },
        },
      },
    });
    const giver = (u: { id: string; username: string }): Giver => ({ username: u.username, nickname: nicknames.get(u.id) ?? null });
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
          givenWater: u.givenWaterPlans.map(({ setBy, ...p }) => ({ ...p, setBy: giver(setBy) })),
          medicines: u.medicines.map((m) => ({
            id: m.id,
            name: m.name,
            dose: m.dose,
            times: m.times,
            setBy: m.setBy ? giver(m.setBy) : null,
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
    const data = clean(input);
    await this.storeMedicine(id, userId, null, data);
    this.changed(userId);
  }

  private async storeMedicine(id: string, userId: string, setById: string | null, data: MedicineInput): Promise<void> {
    const existing = await this.prisma.medicine.findUnique({ where: { id }, select: { userId: true, setById: true } });
    if (existing) {
      // The user's own only by the user, one set for them only by whoever set it.
      if (existing.userId !== userId || existing.setById !== setById) throw appError(404, "NOT_FOUND");
      await this.prisma.medicine.update({ where: { id }, data });
    } else {
      if ((await this.prisma.medicine.count({ where: { userId } })) >= MEDICINES_PER_USER_MAX) throw appError(409, "CONFLICT");
      await this.prisma.medicine.create({ data: { id, userId, setById, ...data } });
    }
  }

  /** Adds or changes a medicine [userId] set for the connected person [username]. */
  async saveMedicineFor(userId: string, username: string, id: string, input: MedicineInput): Promise<void> {
    const peer = await this.peer(userId, username);
    await this.storeMedicine(id, peer, userId, clean(input));
    this.given(peer);
  }

  async removeMedicineFor(userId: string, username: string, id: string): Promise<void> {
    const peer = await this.peer(userId, username);
    await this.prisma.medicine.deleteMany({ where: { id, userId: peer, setById: userId } });
    this.given(peer);
  }

  async setWaterFor(userId: string, username: string, input: GivenWaterInput): Promise<void> {
    if (input.startMinute >= input.endMinute) throw appError(400, "VALIDATION_FAILED");
    const peer = await this.peer(userId, username);
    await this.prisma.givenWaterPlan.upsert({
      where: { userId_setById: { userId: peer, setById: userId } },
      create: { userId: peer, setById: userId, ...input },
      update: input,
    });
    this.given(peer);
  }

  async removeWaterFor(userId: string, username: string): Promise<void> {
    const peer = await this.peer(userId, username);
    await this.prisma.givenWaterPlan.deleteMany({ where: { userId: peer, setById: userId } });
    this.given(peer);
  }

  /** The user no longer wants the water reminders [username] set for them. */
  async refuseWaterFrom(userId: string, username: string): Promise<void> {
    const peer = await this.peer(userId, username);
    await this.prisma.givenWaterPlan.deleteMany({ where: { userId, setById: peer } });
    this.changed(userId);
  }

  /** Also one that someone else set for the user. */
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
