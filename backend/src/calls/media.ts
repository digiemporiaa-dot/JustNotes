import { AccessToken, EgressClient, EncodedFileOutput, EncodedFileType, RoomServiceClient, TrackSource, WebhookReceiver } from "livekit-server-sdk";
import { EgressStatus } from "@livekit/protocol";

/** The LiveKit operations the backend needs. Lets tests substitute a fake. */
export interface MediaGateway {
  /** Public signalling URL handed to the app (wss:// in production). */
  readonly publicUrl: string;
  createRoom(name: string, emptyTimeoutSeconds: number): Promise<void>;
  deleteRoom(name: string): Promise<void>;
  /** Room-scoped, short-lived join token (docs/08-calling.md §6). */
  joinToken(identity: string, displayName: string, room: string, listenOnly?: boolean): Promise<string>;
  /** Verifies a webhook's signature and returns the event, or throws. */
  verifyWebhook(body: string, authHeader: string | undefined): Promise<MediaWebhookEvent>;
  /** Throws if the media server's API cannot be reached (Admin Console health). */
  ping?(): Promise<void>;
  /** The rooms LiveKit holds now and how many people are in each. Throws if LiveKit cannot be reached. */
  liveRooms?(): Promise<Map<string, number>>;
  /**
   * Call recording (D-33): starts an audio-only room-composite egress writing an OGG file to [filepath]
   * (a path on the shared recordings volume). Returns the egress id. Absent on the test fake.
   */
  startAudioEgress?(room: string, filepath: string): Promise<string>;
  /** Stops a running egress; the file is finalised and the egress_ended webhook fires. */
  stopEgress?(egressId: string): Promise<void>;
}

export interface MediaWebhookEvent {
  event: string;
  roomName?: string;
  participantIdentity?: string;
  numParticipants?: number;
  /** Egress events (D-33): the job id, whether it finished and its file's size and length. */
  egressId?: string;
  egressDone?: "complete" | "failed";
  egressSizeBytes?: number;
  egressDurationSec?: number;
}

export const JOIN_TOKEN_TTL_SECONDS = 600;

export class LiveKitGateway implements MediaGateway {
  private readonly rooms: RoomServiceClient;
  private readonly webhooks: WebhookReceiver;
  private readonly egress: EgressClient;

  constructor(
    readonly publicUrl: string,
    apiUrl: string,
    private readonly apiKey: string,
    private readonly apiSecret: string,
  ) {
    this.rooms = new RoomServiceClient(apiUrl, apiKey, apiSecret);
    this.webhooks = new WebhookReceiver(apiKey, apiSecret);
    this.egress = new EgressClient(apiUrl, apiKey, apiSecret);
  }

  async startAudioEgress(room: string, filepath: string): Promise<string> {
    const info = await this.egress.startRoomCompositeEgress(
      room,
      new EncodedFileOutput({ fileType: EncodedFileType.OGG, filepath }),
      { audioOnly: true },
    );
    return info.egressId;
  }

  async stopEgress(egressId: string): Promise<void> {
    await this.egress.stopEgress(egressId);
  }

  async createRoom(name: string, emptyTimeoutSeconds: number): Promise<void> {
    // Only the backend creates rooms (LiveKit `room.auto_create: false`), each for exactly two people.
    await this.rooms.createRoom({ name, maxParticipants: 2, emptyTimeout: emptyTimeoutSeconds, departureTimeout: 20 });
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
    const egress = e.egressInfo;
    const file = egress?.fileResults?.[0];
    return {
      event: e.event,
      roomName: e.room?.name ?? egress?.roomName,
      participantIdentity: e.participant?.identity,
      numParticipants: e.room?.numParticipants,
      egressId: egress?.egressId,
      egressDone:
        egress?.status === EgressStatus.EGRESS_COMPLETE ? "complete" : egress?.status === EgressStatus.EGRESS_FAILED ? "failed" : undefined,
      egressSizeBytes: file ? Number(file.size) : undefined,
      // Egress reports nanoseconds.
      egressDurationSec: file ? Math.round(Number(file.duration) / 1e9) : undefined,
    };
  }
}
