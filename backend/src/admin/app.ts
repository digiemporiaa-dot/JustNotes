import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import type { MediaGateway } from "../calls/media.js";
import type { RealtimeHub } from "../realtime/hub.js";
import { SETTING_DEFS, SETTING_KEYS, type SettingsService } from "../settings/service.js";
import cookie from "@fastify/cookie";
import formbody from "@fastify/formbody";
import Fastify, { type FastifyInstance, type FastifyReply, type FastifyRequest, type FastifyServerOptions } from "fastify";
import type { PrismaClient } from "../generated/prisma/client.js";
import type { Config } from "../config/env.js";
import type { Database } from "../db/database.js";
import { AppError } from "../errors.js";
import { audit } from "../auth/audit.js";
import type { AuthService } from "../auth/service.js";
import { MAX_USERS } from "../auth/service.js";
import { safeEqual } from "../auth/tokens.js";
import { proxyNetworkGuard } from "./network.js";
import { buildLoggerOptions } from "../logger.js";
import { ADMIN_SESSION_POLICY, AdminLoginError, type AdminContext, type AdminService } from "./service.js";
import { csrfField, esc, fmt, page } from "./views.js";
import type { UserDeletion } from "../users/deletion.js";
import type { AiService } from "../ai/service.js";
import { AI_PROVIDER_INFO } from "../ai/client.js";
import { LOCATION_HISTORY, type LocationService } from "../location/service.js";

const COOKIE = "vc_admin";

export interface AdminAppDeps {
  config: Config;
  prisma: PrismaClient;
  database: Database;
  auth: AuthService;
  admin: AdminService;
  /** For the health page; all optional. */
  media?: MediaGateway | null;
  pushEnabled?: boolean;
  realtime?: RealtimeHub;
  settings?: SettingsService;
  /** Location sharing (D-06): shown per user; each view of a point is audited. */
  location?: LocationService;
  /** AI companies for the finance tips (D-39). */
  ai?: AiService;
  /** Deleting a user for good (D-41). */
  deletion?: UserDeletion;
  logger?: FastifyServerOptions["logger"];
}

declare module "fastify" {
  interface FastifyRequest {
    adminCtx?: AdminContext;
  }
}

const UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
const idParams = { type: "object", required: ["id"], properties: { id: { type: "string", pattern: UUID } } } as const;
const csrfBody = {
  type: "object",
  required: ["csrf"],
  additionalProperties: false,
  properties: { csrf: { type: "string", maxLength: 100 } },
} as const;

/** Headers a reverse proxy adds; the SSH tunnel never sends them. */
const PROXY_HEADERS = ["x-forwarded-for", "x-forwarded-host", "x-forwarded-proto", "x-real-ip", "forwarded"] as const;

/**
 * The Admin Console (docs/05-admin-console.md). A separate Fastify instance on its own port, bound
 * to loopback and reached through an SSH tunnel. It cannot read messages, tokens or passwords.
 */
export function buildAdminApp(deps: AdminAppDeps): FastifyInstance {
  const { config, prisma, database, auth, admin } = deps;
  const app = Fastify({
    logger: deps.logger ?? buildLoggerOptions(config),
    genReqId: () => randomUUID(),
    requestIdHeader: false,
    bodyLimit: 16_384,
    ajv: { customOptions: { removeAdditional: false } },
  });

  app.register(cookie);
  app.register(formbody);

  // Defence in depth (D-05): the console is only for the SSH tunnel. A request with a reverse proxy's headers means the
  // admin port was published by mistake (as on 2026-11-30): a bare 404 that does not reveal the console. Also refused:
  // other containers on the shared proxy network (TRUST_PROXY), which reach port 3001 without any proxy header. The
  // tunnel arrives from loopback or the network's gateway.
  const fromProxyNetwork = proxyNetworkGuard(config.TRUST_PROXY);
  app.addHook("onRequest", async (request, reply) => {
    if (PROXY_HEADERS.some((h) => request.headers[h] !== undefined) || fromProxyNetwork(request.socket.remoteAddress)) {
      return reply.status(404).header("Cache-Control", "no-store").type("text/plain; charset=utf-8").send("Not found");
    }
  });

  app.addHook("onSend", async (request, reply) => {
    reply.header("X-Request-Id", request.id);
    reply.header("Cache-Control", "no-store");
    reply.header("X-Content-Type-Options", "nosniff");
    reply.header("X-Frame-Options", "DENY");
    reply.header("Referrer-Policy", "no-referrer");
    // Only the location page may show a map, framed from openstreetmap.org (owner decision 2026-11-03).
    const map = request.routeOptions.url === "/admin/users/:id/location" ? " frame-src https://www.openstreetmap.org;" : "";
    reply.header(
      "Content-Security-Policy",
      `default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none';${map}`,
    );
  });

  const html = (reply: FastifyReply, body: string, status = 200) =>
    reply.status(status).type("text/html; charset=utf-8").send(body);

  app.setErrorHandler((error: Error & { statusCode?: number; validation?: unknown }, request, reply) => {
    if (error instanceof AppError) {
      return html(reply, page("Error", `<p class="error">${esc(error.message)}</p><p><a href="/admin/users">Back</a></p>`), error.statusCode);
    }
    if (error.validation || (error.statusCode && error.statusCode < 500)) {
      return html(reply, page("Bad request", `<p class="error">The request was not valid.</p><p><a href="/admin/users">Back</a></p>`), error.statusCode ?? 400);
    }
    request.log.error({ err: error }, "admin console error");
    return html(reply, page("Error", `<p class="error">Something went wrong. Request ID: ${esc(request.id)}</p>`), 500);
  });
  app.setNotFoundHandler((_req, reply) => html(reply, page("Not found", "<p>Not found.</p>"), 404));

  const setSessionCookie = (reply: FastifyReply, token: string) =>
    reply.setCookie(COOKIE, token, {
      httpOnly: true,
      // Browsers treat http://localhost as a secure context, so Secure cookies work through the tunnel.
      secure: true,
      sameSite: "strict",
      path: "/admin",
      maxAge: Math.floor(ADMIN_SESSION_POLICY.absoluteTtlMs / 1000),
    });

  /** Authenticated pages; state-changing requests must also carry the session's CSRF token. */
  const requireAdmin = async (request: FastifyRequest, reply: FastifyReply) => {
    const ctx = await admin.authenticate(request.cookies[COOKIE]);
    if (!ctx) return reply.redirect("/admin/login", 303);
    if (request.method === "POST") {
      const sent = (request.body as { csrf?: unknown } | undefined)?.csrf;
      if (typeof sent !== "string" || !safeEqual(sent, ctx.session.csrfToken)) {
        request.log.warn("admin csrf check failed");
        return html(reply, page("Forbidden", `<p class="error">The form expired. Go back and try again.</p>`), 403);
      }
    }
    request.adminCtx = ctx;
  };
  const ctxOf = (request: FastifyRequest) => request.adminCtx!;
  const actor = (request: FastifyRequest) => ({ type: "admin" as const, id: ctxOf(request).admin.id });
  const nav = (request: FastifyRequest) => ({ csrf: ctxOf(request).session.csrfToken, username: ctxOf(request).admin.username });

  // ------------------------------------------------------------------ login / logout

  const loginForm = (message?: string) =>
    page(
      "Log in",
      `<div class="card" style="max-width:420px">
        <h1>Administrator login</h1>
        ${message ? `<p class="error">${esc(message)}</p>` : ""}
        <form method="post" action="/admin/login">
          <label for="u">Username</label><input id="u" name="username" autocomplete="username" required maxlength="64">
          <label for="p">Password</label><input id="p" name="password" type="password" autocomplete="current-password" required maxlength="512">
          <label for="t">Authenticator code</label><input id="t" name="totp" inputmode="numeric" autocomplete="one-time-code" pattern="[0-9]{6}" required maxlength="6">
          <p><button class="primary">Log in</button></p>
        </form></div>`,
    );

  app.get("/admin/login", async (_request, reply) => {
    if (!(await admin.isInitialised())) {
      return html(reply, page("Not initialised", `<h1>Not initialised</h1>
        <p>No administrator exists yet. Run the setup command on the server:</p>
        <pre>node dist/cli.js admin:create --username &lt;name&gt;</pre>
        <p class="muted">There is deliberately no web-based admin registration.</p>`));
    }
    return html(reply, loginForm());
  });

  app.post<{ Body: { username: string; password: string; totp: string } }>(
    "/admin/login",
    {
      schema: {
        body: {
          type: "object",
          required: ["username", "password", "totp"],
          additionalProperties: false,
          properties: {
            username: { type: "string", maxLength: 64 },
            password: { type: "string", maxLength: 512 },
            totp: { type: "string", maxLength: 10 },
          },
        },
      },
    },
    async (request, reply) => {
      try {
        const { token } = await admin.login(request.body.username, request.body.password, request.body.totp);
        setSessionCookie(reply, token);
        return reply.redirect("/admin/users", 303);
      } catch (err) {
        if (err instanceof AdminLoginError) {
          const msg = err.reason === "throttled"
            ? `Too many failed attempts. Try again in ${Math.ceil(err.retryAfterMs / 60_000)} minutes.`
            : "Username, password or authenticator code is incorrect.";
          return html(reply, loginForm(msg), err.reason === "throttled" ? 429 : 401);
        }
        throw err;
      }
    },
  );

  app.post("/admin/logout", { preHandler: requireAdmin, schema: { body: csrfBody } }, async (request, reply) => {
    await admin.logout(ctxOf(request));
    reply.clearCookie(COOKIE, { path: "/admin" });
    return reply.redirect("/admin/login", 303);
  });

  app.get("/admin", async (_request, reply) => reply.redirect("/admin/users", 303));

  // ------------------------------------------------------------------ users

  app.get("/admin/users", { preHandler: requireAdmin }, async (request, reply) => {
    const csrf = ctxOf(request).session.csrfToken;
    const users = await prisma.user.findMany({
      orderBy: { slot: "asc" },
      include: { sessions: { where: { revokedAt: null }, orderBy: { lastUsedAt: "desc" } } },
    });
    const shares = deps.location ? await deps.location.overview() : null;
    const locationCell = (userId: string) => {
      if (!shares) return "—";
      const s = shares.get(userId);
      if (!s?.enabled) return `<span class="muted">Off</span>`;
      const when = s.receivedAt ? `updated ${fmt(s.receivedAt)}` : "no point yet";
      return `Sharing · ${when}${s.receivedAt ? `<br><a href="/admin/users/${userId}/location">View location</a>` : ""}`;
    };
    const rows = users.map((u) => {
      const sessions = u.sessions
        .map((s) => `${fmt(s.lastUsedAt)} · ${esc(s.deviceModel ?? "unknown device")} · v${esc(s.appVersionCode ?? "?")}${s.restricted ? " · must change password" : ""}
          <form class="inline" method="post" action="/admin/sessions/${s.id}/revoke">${csrfField(csrf)}<button>End this session</button></form>`)
        .join("<br>") || "—";
      const toggle = u.status === "active" ? "disable" : "enable";
      return `<tr>
        <td>${u.slot}</td><td><strong>${esc(u.username)}</strong></td>
        <td>${esc(u.status)}${u.mustChangePassword ? "<br><span class=muted>must change password</span>" : ""}</td>
        <td>${fmt(u.lastSeenAt)}</td><td>${sessions}</td><td>${locationCell(u.id)}</td>
        <td>
          <form class="inline" method="post" action="/admin/users/${u.id}/reset-password">${csrfField(csrf)}<button>Reset password</button></form>
          <form class="inline" method="post" action="/admin/users/${u.id}/revoke-sessions">${csrfField(csrf)}<button>Revoke sessions</button></form>
          <form class="inline" method="post" action="/admin/users/${u.id}/${toggle}">${csrfField(csrf)}<button class="danger">${toggle === "disable" ? "Disable" : "Enable"}</button></form>
          ${deps.deletion ? `<a class="danger" href="/admin/users/${u.id}/delete">Delete…</a>` : ""}
        </td></tr>`;
    });
    const create = users.length < MAX_USERS
      ? `<div class="card"><h2>Create user (${users.length} of ${MAX_USERS})</h2>
          <form method="post" action="/admin/users">${csrfField(csrf)}
            <label for="nu">Username (3–32: a-z, 0-9, dot, dash, underscore)</label>
            <input id="nu" name="username" required maxlength="32" pattern="[a-zA-Z0-9._-]{3,32}">
            <p><button class="primary">Create with temporary password</button></p></form></div>`
      : `<p class="muted">All ${MAX_USERS} user accounts exist. No more can be created.</p>`;
    const connections = await prisma.connection.findMany({ include: { userA: true, userB: true }, orderBy: { createdAt: "asc" } });
    const connectionLine = connections.length
      ? `<h2>Connections</h2><ul>${connections
          .map((c) => `<li><strong>${esc(c.userA.username)}</strong> ↔ <strong>${esc(c.userB.username)}</strong> since ${fmt(c.createdAt)}</li>`)
          .join("")}</ul><p class="muted">A connection stays until one of the two users is deleted. Users pair by scanning a QR code in the app.</p>`
      : `<p class="muted">No users are connected yet (they pair by scanning a QR code in the app).</p>`;
    return html(reply, page("Users", `<h1>Users</h1>${connectionLine}
      <table><thead><tr><th>Slot</th><th>Username</th><th>Status</th><th>Last seen</th><th>Active sessions</th><th>Location</th><th>Actions</th></tr></thead>
      <tbody>${rows.join("") || `<tr><td colspan="7" class="muted">No users yet.</td></tr>`}</tbody></table>${create}`, nav(request)));
  });

  // The latest shared point on a map, with the user's last LOCATION_HISTORY points (D-06). Opening this
  // page is audited. ?p=<n> puts the n-th newest point on the map instead of the latest.
  app.get<{ Params: { id: string }; Querystring: { p?: number } }>(
    "/admin/users/:id/location",
    {
      preHandler: requireAdmin,
      schema: {
        params: idParams,
        querystring: { type: "object", additionalProperties: false, properties: { p: { type: "integer", minimum: 0, maximum: 99 } } },
      },
    },
    async (request, reply) => {
      const user = await prisma.user.findUnique({ where: { id: request.params.id } });
      if (!user || !deps.location) throw new AppError(404, "NOT_FOUND", "User not found.");
      const v = await deps.location.viewByAdmin(user.id, actor(request).id);
      const points = v?.share.enabled ? v.points : [];
      const selected = points[Math.min(request.query.p ?? 0, Math.max(points.length - 1, 0))];
      const base = `/admin/users/${user.id}/location`;
      const body = selected
        ? (() => {
            const lat = selected.latitude.toFixed(5);
            const lng = selected.longitude.toFixed(5);
            // About 1 km around a precise point, wider for an approximate one.
            const d = selected.precision === "precise" ? 0.006 : 0.05;
            const bbox = [selected.longitude - d, selected.latitude - d, selected.longitude + d, selected.latitude + d].map((n) => n.toFixed(5)).join(",");
            const embed = `https://www.openstreetmap.org/export/embed.html?bbox=${bbox}&amp;layer=mapnik&amp;marker=${lat},${lng}`;
            const osm = (la: string, lo: string) => `https://www.openstreetmap.org/?mlat=${la}&amp;mlon=${lo}#map=16/${la}/${lo}`;
            const rows = points
              .map((pt, n) => {
                const la = pt.latitude.toFixed(5);
                const lo = pt.longitude.toFixed(5);
                const here = pt === selected;
                return `<tr${here ? ' style="font-weight:600"' : ""}><td>${n + 1}</td><td>${fmt(pt.capturedAt)}</td>
                  <td><code>${la}, ${lo}</code></td><td>${Math.round(pt.accuracyM)} m (${esc(pt.precision)})</td>
                  <td>${here ? "on the map" : `<a href="${base}?p=${n}">Show on map</a>`} ·
                  <a href="${osm(la, lo)}" target="_blank" rel="noopener noreferrer">OpenStreetMap</a></td></tr>`;
              })
              .join("");
            return `<iframe title="Map" src="${embed}" style="width:100%;height:420px;border:1px solid #ccc;border-radius:8px"></iframe>
              <p class="muted">Map tiles load from openstreetmap.org in this browser.</p>
              <h2>Last ${points.length} location${points.length === 1 ? "" : "s"}</h2>
              <table><thead><tr><th>#</th><th>Taken on the phone</th><th>Latitude, longitude</th><th>Accuracy</th><th></th></tr></thead>
              <tbody>${rows}</tbody></table>`;
          })()
        : `<p class="muted">${esc(user.username)} is not sharing a location right now.</p>`;
      return html(reply, page("Location", `<h1>Location of ${esc(user.username)}</h1>${body}
        <p class="muted">The app sends the location each time it is opened and, when allowed, about every 15 minutes; the last ${LOCATION_HISTORY} are kept and
        older ones are deleted. This view was recorded in the audit log.</p>
        <p><a href="/admin/users">Back to users</a></p>`, nav(request)));
    },
  );

  const showTemporaryPassword = (request: FastifyRequest, reply: FastifyReply, username: string, password: string, what: string) =>
    html(reply, page("Temporary password", `<h1>${esc(what)}</h1>
      <p>Temporary password for <strong>${esc(username)}</strong>. It is shown <strong>only once</strong> and is not stored.
      Give it to the user in person or over another trusted channel. They must choose a new password at first login.</p>
      <p><code class="secret">${esc(password)}</code></p>
      <p><a href="/admin/users">Back to users</a></p>`, nav(request)));

  app.post<{ Body: { csrf: string; username: string } }>(
    "/admin/users",
    {
      preHandler: requireAdmin,
      schema: {
        body: {
          type: "object",
          required: ["csrf", "username"],
          additionalProperties: false,
          properties: { csrf: { type: "string", maxLength: 100 }, username: { type: "string", maxLength: 64 } },
        },
      },
    },
    async (request, reply) => {
      const { user, temporaryPassword } = await auth.createUser(request.body.username, actor(request));
      return showTemporaryPassword(request, reply, user.username, temporaryPassword, "User created");
    },
  );

  app.post<{ Params: { id: string } }>(
    "/admin/users/:id/reset-password",
    { preHandler: requireAdmin, schema: { params: idParams, body: csrfBody } },
    async (request, reply) => {
      const user = await prisma.user.findUnique({ where: { id: request.params.id } });
      if (!user) throw new AppError(404, "NOT_FOUND", "User not found.");
      const password = await auth.resetPassword(user.id, actor(request));
      return showTemporaryPassword(request, reply, user.username, password, "Password reset — all sessions ended");
    },
  );

  app.post<{ Params: { id: string } }>(
    "/admin/users/:id/revoke-sessions",
    { preHandler: requireAdmin, schema: { params: idParams, body: csrfBody } },
    async (request, reply) => {
      await auth.revokeUserSessions(request.params.id, "admin_revoke", actor(request));
      return reply.redirect("/admin/users", 303);
    },
  );

  for (const [path, status] of [["disable", "disabled"], ["enable", "active"]] as const) {
    app.post<{ Params: { id: string } }>(
      `/admin/users/:id/${path}`,
      { preHandler: requireAdmin, schema: { params: idParams, body: csrfBody } },
      async (request, reply) => {
        await auth.setUserStatus(request.params.id, status, actor(request));
        return reply.redirect("/admin/users", 303);
      },
    );
  }

  const { deletion } = deps;
  if (deletion) {
    app.get<{ Params: { id: string } }>("/admin/users/:id/delete", { preHandler: requireAdmin, schema: { params: idParams } }, async (request, reply) => {
      const user = await prisma.user.findUnique({
        where: { id: request.params.id },
        include: { connectionsAsA: { include: { userB: true } }, connectionsAsB: { include: { userA: true } } },
      });
      if (!user) throw new AppError(404, "NOT_FOUND", "User not found.");
      const peers = [...user.connectionsAsA.map((c) => c.userB.username), ...user.connectionsAsB.map((c) => c.userA.username)].sort();
      const name = `<strong>${esc(user.username)}</strong>`;
      return html(reply, page("Delete user", `<h1>Delete ${name}?</h1>
        <div class="card"><p>This cannot be undone. It deletes:</p><ul>
          <li>the account, and signs ${name} out on their phone</li>
          <li>all their notes, and the lines they added to other people's notes</li>
          <li>their water and medicine reminders, clock alarms, finance, loans and location, and the reminders they set for others</li>
          ${peers.length ? `<li>for ${peers.map((p) => `<strong>${esc(p)}</strong>`).join(", ")}: the connection with ${name}, their chat, call history, snaps and Party/Date/Gift photos together</li>` : ""}
        </ul><p class="muted">Database backups made before this keep the data until they are deleted in turn. To only keep ${name} out, use Disable instead.</p>
        <form method="post" action="/admin/users/${user.id}/delete">${csrfField(ctxOf(request).session.csrfToken)}
          <label for="un">Type the username to confirm</label>
          <input id="un" name="username" required maxlength="64" autocomplete="off" autocapitalize="none" spellcheck="false">
          <p><button class="danger">Delete for good</button></p></form></div>
        <p><a href="/admin/users">Back to users</a></p>`, nav(request)));
    });

    app.post<{ Params: { id: string }; Body: { csrf: string; username: string } }>(
      "/admin/users/:id/delete",
      {
        preHandler: requireAdmin,
        schema: {
          params: idParams,
          body: {
            type: "object",
            required: ["csrf", "username"],
            additionalProperties: false,
            properties: { csrf: { type: "string", maxLength: 100 }, username: { type: "string", maxLength: 64 } },
          },
        },
      },
      async (request, reply) => {
        await deletion.delete(request.params.id, request.body.username, actor(request).id);
        return reply.redirect("/admin/users", 303);
      },
    );
  }

  app.post<{ Params: { id: string } }>(
    "/admin/sessions/:id/revoke",
    { preHandler: requireAdmin, schema: { params: idParams, body: csrfBody } },
    async (request, reply) => {
      const session = await prisma.session.findUnique({ where: { id: request.params.id } });
      if (!session) throw new AppError(404, "NOT_FOUND", "Session not found.");
      await auth.revokeSession(session.id, "admin_revoke");
      const a = actor(request);
      await audit(prisma, { actorType: a.type, actorId: a.id, action: "admin.session_revoked", targetType: "session", targetId: session.id });
      return reply.redirect("/admin/users", 303);
    },
  );

  // ------------------------------------------------------------------ own account

  app.get("/admin/account", { preHandler: requireAdmin }, async (request, reply) => {
    const csrf = ctxOf(request).session.csrfToken;
    return html(reply, page("Account", `<h1>Your admin account</h1>
      <div class="card"><h2>Change password</h2>
      <p class="muted">Needs your current password and a fresh code from your authenticator app. Afterwards every admin session ends and you sign in again.
      To re-enrol the authenticator, use <code>node dist/cli.js admin:reset</code> on the server.</p>
      <form method="post" action="/admin/account/password">${csrfField(csrf)}
        <label for="cp">Current password</label><input id="cp" name="currentPassword" type="password" required autocomplete="current-password">
        <label for="np">New password (at least 16 characters)</label><input id="np" name="newPassword" type="password" required minlength="16" autocomplete="new-password">
        <label for="tc">Authenticator code</label><input id="tc" name="totp" required inputmode="numeric" pattern="[0-9]{6}" autocomplete="one-time-code">
        <p><button class="primary">Change password</button></p>
      </form></div>`, nav(request)));
  });

  app.post<{ Body: { csrf: string; currentPassword: string; newPassword: string; totp: string } }>(
    "/admin/account/password",
    {
      preHandler: requireAdmin,
      schema: {
        body: {
          type: "object",
          required: ["csrf", "currentPassword", "newPassword", "totp"],
          additionalProperties: false,
          properties: {
            csrf: { type: "string", maxLength: 100 },
            currentPassword: { type: "string", maxLength: 512 },
            newPassword: { type: "string", maxLength: 512 },
            totp: { type: "string", maxLength: 10 },
          },
        },
      },
    },
    async (request, reply) => {
      const { currentPassword, newPassword, totp } = request.body;
      await admin.changePassword(ctxOf(request), currentPassword, newPassword, totp);
      reply.clearCookie(COOKIE, { path: "/admin" });
      return html(reply, page("Password changed", `<h1>Password changed</h1><p>Every admin session has ended. <a href="/admin/login">Sign in</a> with the new password.</p>`));
    },
  );

  // ------------------------------------------------------------------ health & audit

  app.get("/admin/health", { preHandler: requireAdmin }, async (request, reply) => {
    const readiness = await database.checkReadiness(config.READINESS_DB_TIMEOUT_MS);
    const mem = process.memoryUsage();
    const rows: [string, string][] = [
      ["Database", readiness.ready ? "ready" : `not ready (${readiness.problems.join(", ")})`],
      ["Pending migrations", readiness.pendingMigrations.join(", ") || "none"],
      ["Process uptime", `${Math.floor(process.uptime() / 60)} min`],
      ["Memory (RSS)", `${Math.round(mem.rss / 1_048_576)} MB`],
      ["Node.js", process.version],
      ["LiveKit", await livekitStatus(deps.media)],
      ["Push notifications (FCM)", deps.pushEnabled ? "configured" : "not configured: calls ring only while the app is open"],
      ["Open app connections (live signals)", deps.realtime ? String(deps.realtime.total()) : "not enabled"],
      ["Last backup", await backupStatus(config.BACKUP_STATUS_FILE)],
    ];
    return html(reply, page("Health", `<h1>Health</h1><table><tbody>${rows
      .map(([k, v]) => `<tr><th>${esc(k)}</th><td>${esc(v)}</td></tr>`).join("")}</tbody></table>`, nav(request)));
  });

  app.get<{ Querystring: { before?: string } }>(
    "/admin/audit",
    {
      preHandler: requireAdmin,
      schema: { querystring: { type: "object", additionalProperties: false, properties: { before: { type: "string", pattern: "^[0-9]{1,19}$" } } } },
    },
    async (request, reply) => {
      const before = request.query.before ? BigInt(request.query.before) : undefined;
      const events = await prisma.auditEvent.findMany({
        where: before ? { id: { lt: before } } : {},
        orderBy: { id: "desc" },
        take: 100,
      });
      const rows = events.map((e) => `<tr><td>${fmt(e.occurredAt)}</td><td>${esc(e.action)}</td>
        <td>${esc(e.actorType)}${e.actorId ? ` <span class=muted>${esc(e.actorId.slice(0, 8))}</span>` : ""}</td>
        <td>${e.targetId ? `${esc(e.targetType)} <span class=muted>${esc(e.targetId.slice(0, 8))}</span>` : "—"}</td>
        <td>${esc(e.ipTruncated ?? "—")}</td><td class="muted">${esc(e.metadata ? JSON.stringify(e.metadata) : "")}</td></tr>`);
      const last = events.at(-1);
      const more = events.length === 100 && last ? `<p><a href="/admin/audit?before=${last.id}">Older events</a></p>` : "";
      return html(reply, page("Audit log", `<h1>Audit log</h1><p class="muted">Read-only. Events cannot be edited or deleted here.</p>
        <table><thead><tr><th>Time</th><th>Action</th><th>Actor</th><th>Target</th><th>IP (truncated)</th><th>Details</th></tr></thead>
        <tbody>${rows.join("") || `<tr><td colspan="6" class="muted">No events.</td></tr>`}</tbody></table>${more}`, nav(request)));
    },
  );

  // ------------------------------------------------------------------ settings (docs/05 §5)

  const settings = deps.settings;
  if (settings) {
    app.get("/admin/settings", { preHandler: requireAdmin }, async (request, reply) => {
      const csrf = ctxOf(request).session.csrfToken;
      const values = await settings.all();
      const forms = SETTING_KEYS.map((key) => {
        const def = SETTING_DEFS[key];
        const current = values[key];
        const id = `s-${key.replace(/\W/g, "-")}`;
        const input =
          def.kind === "enum"
            ? `<select id="${id}" name="value">${def.values.map((v) => `<option${v === current ? " selected" : ""}>${esc(v)}</option>`).join("")}</select>`
            : def.kind === "int"
              ? `<input id="${id}" name="value" type="number" min="${def.min}" max="${def.max}" value="${esc(String(current))}" required>`
              : def.kind === "hex"
                ? `<input id="${id}" name="value" maxlength="64" pattern="([0-9a-fA-F]{64})?" value="${esc(String(current))}">`
                : `<select id="${id}" name="value"><option value="true"${current === true ? " selected" : ""}>on</option><option value="false"${current === false ? " selected" : ""}>off</option></select>`;
        return `<form class="card" method="post" action="/admin/settings">${csrfField(csrf)}<input type="hidden" name="key" value="${esc(key)}">
          <label for="${id}"><strong>${esc(def.label)}</strong> <span class="muted">(${esc(key)})</span></label>${input}
          <p><button>Save</button></p></form>`;
      });
      return html(reply, page("Settings", `<h1>Settings</h1><p class="muted">Changes apply within about 10 seconds and are recorded in the audit log.</p>${forms.join("")}`, nav(request)));
    });

    app.post<{ Body: { csrf: string; key: string; value: string } }>(
      "/admin/settings",
      {
        preHandler: requireAdmin,
        schema: {
          body: {
            type: "object",
            required: ["csrf", "key", "value"],
            additionalProperties: false,
            properties: { csrf: { type: "string", maxLength: 100 }, key: { type: "string", maxLength: 64 }, value: { type: "string", maxLength: 80 } },
          },
        },
      },
      async (request, reply) => {
        await settings.set(request.body.key, request.body.value, ctxOf(request).admin.id);
        return reply.redirect("/admin/settings", 303);
      },
    );
  }

  // ------------------------------------------------------------------ AI keys (D-39)

  const ai = deps.ai;
  if (ai) {
    const aiBody = {
      type: "object",
      required: ["csrf", "provider"],
      additionalProperties: false,
      properties: { csrf: { type: "string", maxLength: 100 }, provider: { type: "string", maxLength: 20 } },
    } as const;

    const aiPage = async (request: FastifyRequest, reply: FastifyReply, result?: { provider: string; problem: string | null }) => {
      const csrf = ctxOf(request).session.csrfToken;
      const cards = (await ai.list()).map((p) => {
        const info = AI_PROVIDER_INFO[p.provider];
        const hidden = `${csrfField(csrf)}<input type="hidden" name="provider" value="${esc(p.provider)}">`;
        const tested = result?.provider === p.provider
          ? result.problem === null ? `<p><strong>It works.</strong></p>` : `<p class="error">${esc(result.problem)}</p>`
          : "";
        const button = (action: string, label: string, cls = "") =>
          `<form class="inline" method="post" action="/admin/ai/${action}">${hidden}<button${cls ? ` class="${cls}"` : ""}>${label}</button></form>`;
        return `<section class="card"><h2>${esc(info.label)}${p.active ? ` <span class="muted">(in use)</span>` : ""}</h2>${tested}
          ${p.provider === "local" ? `<p class="muted">Your own AI server. No company sees the entries and answers cost nothing, but it is slower and its tips can be weaker. It gets the sums by category and only the 15 largest entries.</p>` : ""}
          <form method="post" action="/admin/ai" autocomplete="off">${hidden}
            <label for="k-${p.provider}">API key ${p.keyHint ? `<span class="muted">(saved, ends in ${esc(p.keyHint)}; leave empty to keep it)</span>` : ""}</label>
            <input id="k-${p.provider}" name="key" type="password" maxlength="400" autocomplete="new-password" spellcheck="false"${p.keyHint ? "" : " required"}>
            <label for="m-${p.provider}">Model</label>
            <input id="m-${p.provider}" name="model" maxlength="80" value="${esc(p.model)}" spellcheck="false">
            ${p.provider === "local" ? `<p><label><input type="checkbox" name="think" value="on"${p.think ? " checked" : ""}> Think first <span class="muted">(slower; others who ask wait meanwhile. Press Save, then Test)</span></label></p>` : ""}
            <p><button class="primary">Save</button></p></form>
          ${p.keyHint ? `<p>${button("test", "Test")} ${p.active ? "" : button("use", "Use this one")} ${button("remove", "Remove key", "danger")}</p>` : ""}</section>`;
      });
      return html(reply, page("AI", `<h1>AI for the finance tips</h1>
        <p class="muted">When a user asks for tips, the month's finance entries with their notes go to the company in use, without the user's name. Each request is paid by the account the key belongs to; "Test" makes one small request. Keys are stored encrypted and never shown again.</p>${cards.join("")}`, nav(request)));
    };

    app.get("/admin/ai", { preHandler: requireAdmin }, (request, reply) => aiPage(request, reply));

    app.post<{ Body: { csrf: string; provider: string; model: string; key: string; think?: "on" } }>(
      "/admin/ai",
      {
        preHandler: requireAdmin,
        schema: {
          body: {
            ...aiBody,
            required: ["csrf", "provider", "model", "key"],
            properties: { ...aiBody.properties, model: { type: "string", maxLength: 80 }, key: { type: "string", maxLength: 400 }, think: { type: "string", enum: ["on"] } },
          },
        },
      },
      async (request, reply) => {
        await ai.save(request.body.provider, request.body.model, request.body.key, ctxOf(request).admin.id, request.body.think === "on");
        return reply.redirect("/admin/ai", 303);
      },
    );
    app.post<{ Body: { csrf: string; provider: string } }>("/admin/ai/test", { preHandler: requireAdmin, schema: { body: aiBody } }, async (request, reply) =>
      aiPage(request, reply, { provider: request.body.provider, problem: await ai.test(request.body.provider) }),
    );
    app.post<{ Body: { csrf: string; provider: string } }>("/admin/ai/use", { preHandler: requireAdmin, schema: { body: aiBody } }, async (request, reply) => {
      await ai.use(request.body.provider, ctxOf(request).admin.id);
      return reply.redirect("/admin/ai", 303);
    });
    app.post<{ Body: { csrf: string; provider: string } }>("/admin/ai/remove", { preHandler: requireAdmin, schema: { body: aiBody } }, async (request, reply) => {
      await ai.remove(request.body.provider, ctxOf(request).admin.id);
      return reply.redirect("/admin/ai", 303);
    });
  }

  // ------------------------------------------------------------------ calls (D-12: kept 24 h)

  app.get("/admin/calls", { preHandler: requireAdmin }, async (request, reply) => {
    const calls = await prisma.call.findMany({
      orderBy: { createdAt: "desc" },
      take: 50,
      include: { caller: true, callee: true, diagnostics: { include: { user: true } } },
    });
    const quality = (summary: unknown) => {
      const s = (summary ?? {}) as Record<string, unknown>;
      const pick = ["rttMsAvg", "jitterMsMax", "lossPct", "recvKbpsAvg", "recvResMax", "recvFpsAvg", "qualityLimitation", "videoFreezes", "videoFreezeSec", "recvSizeMid", "recvSmallPct", "encoder", "recvSizeChanges", "path", "reconnects"];
      const shown = pick.filter((k) => s[k] !== undefined && s[k] !== null).map((k) => `${esc(k)}=${esc(String(s[k]))}`).join(" · ");
      return `${shown || "—"}<details><summary class="muted">all values</summary><code>${esc(JSON.stringify(s))}</code></details>`;
    };
    const rows = calls.map((c) => {
      const duration = c.activeAt && c.endedAt ? `${Math.round((c.endedAt.getTime() - c.activeAt.getTime()) / 1000)} s` : "—";
      const diag = c.diagnostics.map((d) => `<strong>${esc(d.user.username)}</strong>: ${quality(d.summary)}`).join("<br>") || `<span class="muted">none reported</span>`;
      return `<tr><td>${fmt(c.createdAt)}</td><td>${esc(c.caller.username)} → ${esc(c.callee.username)}</td><td>${esc(c.kind)}</td>
        <td>${esc(c.status)}${c.endReason ? `<br><span class=muted>${esc(c.endReason)}</span>` : ""}</td><td>${duration}</td><td>${diag}</td></tr>`;
    });
    return html(reply, page("Calls", `<h1>Calls</h1>
      <p class="muted">Call records and quality summaries are deleted 24 hours after the call (D-12). Numbers only: no media, no IP addresses.</p>
      <table><thead><tr><th>Started</th><th>Who</th><th>Kind</th><th>Outcome</th><th>Connected for</th><th>Quality (per phone)</th></tr></thead>
      <tbody>${rows.join("") || `<tr><td colspan="6" class="muted">No calls in the last 24 hours.</td></tr>`}</tbody></table>`, nav(request)));
  });

  return app;
}

async function livekitStatus(media: MediaGateway | null | undefined): Promise<string> {
  if (!media) return "not configured: calling returns MEDIA_UNAVAILABLE";
  if (!media.ping) return "configured";
  try {
    let timer: NodeJS.Timeout | undefined;
    const timeout = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error("timeout")), 2_000);
    });
    try {
      await Promise.race([media.ping(), timeout]);
    } finally {
      clearTimeout(timer);
    }
    return "reachable";
  } catch {
    return "configured but NOT reachable";
  }
}

async function backupStatus(file: string | undefined): Promise<string> {
  if (!file) return "not reported (BACKUP_STATUS_FILE not set)";
  try {
    const at = new Date((await readFile(file, "utf8")).trim());
    if (Number.isNaN(at.getTime())) return "status file unreadable";
    const hours = (Date.now() - at.getTime()) / 3_600_000;
    return `${at.toISOString().slice(0, 16).replace("T", " ")} UTC (${hours.toFixed(1)} h ago)${hours > 36 ? " — OLDER THAN 36 HOURS" : ""}`;
  } catch {
    return "no successful backup reported yet";
  }
}
