import { AccessToken, RoomServiceClient, TrackSource, WebhookReceiver } from "livekit-server-sdk";

/** The LiveKit operations the backend needs. Lets tests substitute a fake. */
export interface MediaGateway {
  /** Public signalling URL handed to the app (wss:// in production). */
  readonly publicUrl: string;
  /** [video]: the phones hold the picture back a little (see VIDEO_BUFFER_MS). */
  createRoom(name: string, emptyTimeoutSeconds: number, video?: boolean): Promise<void>;
  deleteRoom(name: string): Promise<void>;
  /** Room-scoped, short-lived join token (docs/08-calling.md §6). */
  joinToken(identity: string, displayName: string, room: string, listenOnly?: boolean): Promise<string>;
  /** Verifies a webhook's signature and returns the event, or throws. */
  verifyWebhook(body: string, authHeader: string | undefined): Promise<MediaWebhookEvent>;
  /** Throws if the media server's API cannot be reached (Admin Console health). */
  ping?(): Promise<void>;
  /** The rooms LiveKit holds now and how many people are in each. Throws if LiveKit cannot be reached. */
  liveRooms?(): Promise<Map<string, number>>;
}

export interface MediaWebhookEvent {
  event: string;
  roomName?: string;
  participantIdentity?: string;
  numParticipants?: number;
}

export const JOIN_TOKEN_TTL_SECONDS = 600;

/**
 * How long a phone keeps received video before showing it, so that data arriving in bursts does not stop the picture (owner
 * 2026-12-24: 5 to 11 stops a minute with hardly any loss). LiveKit aims at ten times the measured jitter between these two;
 * without the upper one it was 250 ms on the owner's phones, too long for talking.
 */
export const VIDEO_BUFFER_MS = { min: 100, max: 200 } as const;

export class LiveKitGateway implements MediaGateway {
  private readonly rooms: RoomServiceClient;
  private readonly webhooks: WebhookReceiver;

  constructor(
    readonly publicUrl: string,
    apiUrl: string,
    private readonly apiKey: string,
    private readonly apiSecret: string,
  ) {
    this.rooms = new RoomServiceClient(apiUrl, apiKey, apiSecret);
    this.webhooks = new WebhookReceiver(apiKey, apiSecret);
  }

  async createRoom(name: string, emptyTimeoutSeconds: number, video = false): Promise<void> {
    // Only the backend creates rooms (LiveKit `room.auto_create: false`), each for exactly two people.
    await this.rooms.createRoom({
      name,
      maxParticipants: 2,
      emptyTimeout: emptyTimeoutSeconds,
      departureTimeout: 20,
      ...(video ? { minPlayoutDelay: VIDEO_BUFFER_MS.min, maxPlayoutDelay: VIDEO_BUFFER_MS.max } : {}),
    });
  }

  async deleteRoom(name: string): Promise<void> {
    await this.rooms.deleteRoom(name);
  }

  async ping(): Promise<void> {
    await this.rooms.listRooms();
  }

  async liveRooms(): Promise<Map<string, number>> {
    const rooms = await this.rooms.listRooms();
    return new Map(rooms.map((r) => [r.name, r.numParticipants]));
  }

  async joinToken(identity: string, displayName: string, room: string, listenOnly = false): Promise<string> {
    const token = new AccessToken(this.apiKey, this.apiSecret, { identity, name: displayName, ttl: JOIN_TOKEN_TTL_SECONDS });
    // Least privilege: join this one room, publish camera and microphone only, no screen share, no
    // room creation or admin. Data messages are allowed for in-call controls only ("switch their
    // camera", docs/08 §10.4); chat never goes over them. The room holds exactly two people.
    token.addGrant({
      roomJoin: true,
      room,
      // Walkie-talkie (D-26): the listening phone can never send its microphone, camera or data.
      canPublish: !listenOnly,
      canSubscribe: true,
      canPublishData: !listenOnly,
      canPublishSources: listenOnly ? [] : [TrackSource.CAMERA, TrackSource.MICROPHONE],
      canUpdateOwnMetadata: false,
      roomCreate: false,
      roomAdmin: false,
      hidden: false,
    });
    return token.toJwt();
  }

  async verifyWebhook(body: string, authHeader: string | undefined): Promise<MediaWebhookEvent> {
    const e = await this.webhooks.receive(body, authHeader);
    return {
      event: e.event,
      roomName: e.room?.name,
      participantIdentity: e.participant?.identity,
      numParticipants: e.room?.numParticipants,
    };
  }
}
