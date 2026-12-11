export interface Env {
  DB: D1Database;
  JWT_SECRET: string;
  GH_PAT: string; // GitHub PAT with Actions:write
}

async function sha256(text: string): Promise<string> {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(buf))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    if (url.pathname === "/api/v1/health") {
      return Response.json({ ok: true, service: "cloudflare-d1" });
    }

    if (url.pathname === "/api/v1/auth/register" && req.method === "POST") {
      const { email, password } = await req.json<any>();
      const id = crypto.randomUUID();
      const hash = await sha256(`${env.JWT_SECRET}:${password}`);
      try {
        await env.DB.prepare("INSERT INTO users (id, email, password_hash) VALUES (?, ?, ?)")
          .bind(id, email.toLowerCase().trim(), hash)
          .run();
      } catch (err) {
        return Response.json({ detail: "Email already registered" }, { status: 409 });
      }
      return Response.json({ user_id: id, token: `${id}.${await sha256(id + env.JWT_SECRET)}` });
    }

    if (url.pathname === "/api/v1/auth/login" && req.method === "POST") {
      const { email, password } = await req.json<any>();
      const hash = await sha256(`${env.JWT_SECRET}:${password}`);
      const row = await env.DB.prepare("SELECT id FROM users WHERE email = ? AND password_hash = ?")
        .bind(email.toLowerCase().trim(), hash)
        .first<{ id: string }>();
      if (!row) return Response.json({ detail: "Invalid credentials" }, { status: 401 });
      return Response.json({ user_id: row.id, token: `${row.id}.${await sha256(row.id + env.JWT_SECRET)}` });
    }

    // Verify Bearer token for protected endpoints
    const auth = req.headers.get("Authorization")?.replace("Bearer ", "") || "";
    const [userId, sig] = auth.split(".");
    if (!userId || sig !== (await sha256(userId + env.JWT_SECRET))) {
      return Response.json({ detail: "Unauthorized" }, { status: 401 });
    }

    if (url.pathname === "/api/v1/sync/outbox" && req.method === "POST") {
      const { events } = await req.json<any>();
      const stmt = env.DB.prepare(
        "INSERT OR IGNORE INTO outbox_events (id, user_id, event_type, job_id, payload_json) VALUES (?, ?, ?, ?, ?)"
      );
      const list = events || [];
      if (list.length > 0) {
        await env.DB.batch(
          list.map((e: any) =>
            stmt.bind(e.id || crypto.randomUUID(), userId, e.type, e.job_id, JSON.stringify(e.payload || {}))
          )
        );
      }
      return Response.json({ synced: list.length });
    }

    if (url.pathname === "/api/v1/profiles" && (req.method === "GET" || req.method === "PUT")) {
      if (req.method === "GET") {
        const row = await env.DB.prepare("SELECT profile_json FROM user_profiles WHERE user_id = ?")
          .bind(userId)
          .first<{ profile_json: string }>();
        return Response.json({ user_id: userId, profile: row ? JSON.parse(row.profile_json) : null });
      }
      const { profile } = await req.json<any>();
      await env.DB.prepare(
        `INSERT INTO user_profiles (user_id, profile_json, updated_at)
         VALUES (?, ?, CURRENT_TIMESTAMP)
         ON CONFLICT(user_id) DO UPDATE SET
           profile_json = excluded.profile_json,
           updated_at = CURRENT_TIMESTAMP`
      )
        .bind(userId, JSON.stringify(profile || {}))
        .run();
      return Response.json({ user_id: userId, saved: true });
    }

    return Response.json({ detail: "Not found" }, { status: 404 });
  },

  // 6-hour trigger immune to GitHub's 60-day schedule pause
  async scheduled(_event: ScheduledEvent, env: Env) {
    await fetch(
      "https://api.github.com/repos/farazsocialh-jpg/ApplyAllAI/actions/workflows/sync_jobs.yml/dispatches",
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${env.GH_PAT}`,
          "User-Agent": "applyallai-cron",
          Accept: "application/vnd.github+json",
        },
        body: JSON.stringify({ ref: "main" }),
      }
    );
  },
};
