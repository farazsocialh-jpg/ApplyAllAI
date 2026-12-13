export interface Env {
  DB: D1Database;
  JWT_SECRET: string;
  GH_PAT: string; // GitHub PAT with Actions:write
  CORS_ORIGIN?: string; // Optional: pin the allowed origin instead of "*"
  BRAVE_SEARCH_KEY?: string; // Optional: people lookup returns [] when unset
}

// ---------- Password hashing (PBKDF2-SHA256, WebCrypto) ----------

const PBKDF2_ITERATIONS = 100_000;
const PBKDF2_KEY_BITS = 256;
const SALT_BYTES = 16;

function toBase64(bytes: Uint8Array): string {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin);
}

function fromBase64(text: string): Uint8Array {
  const bin = atob(text);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function pbkdf2(password: string, salt: Uint8Array, iterations: number): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(password),
    "PBKDF2",
    false,
    ["deriveBits"]
  );
  const bits = await crypto.subtle.deriveBits(
    { name: "PBKDF2", salt, iterations, hash: "SHA-256" },
    key,
    PBKDF2_KEY_BITS
  );
  return new Uint8Array(bits);
}

/** Format: pbkdf2$<iterations>$<salt-b64>$<hash-b64> */
async function hashPassword(password: string): Promise<string> {
  const salt = crypto.getRandomValues(new Uint8Array(SALT_BYTES));
  const hash = await pbkdf2(password, salt, PBKDF2_ITERATIONS);
  return `pbkdf2$${PBKDF2_ITERATIONS}$${toBase64(salt)}$${toBase64(hash)}`;
}

function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

async function verifyPassword(password: string, stored: string | null | undefined): Promise<boolean> {
  if (!stored) return false;
  const parts = stored.split("$");
  if (parts.length !== 4 || parts[0] !== "pbkdf2") return false;
  const iterations = Number.parseInt(parts[1], 10);
  if (!Number.isFinite(iterations) || iterations < 1) return false;
  let salt: Uint8Array;
  try {
    salt = fromBase64(parts[2]);
  } catch {
    return false;
  }
  const candidate = await pbkdf2(password, salt, iterations);
  return timingSafeEqual(toBase64(candidate), parts[3]);
}

// ---------- CORS ----------

function corsHeaders(env: Env, req: Request): Record<string, string> {
  const origin = env.CORS_ORIGIN || req.headers.get("Origin") || "*";
  return {
    "Access-Control-Allow-Origin": origin,
    "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Access-Control-Max-Age": "86400",
    Vary: "Origin",
  };
}

function json(env: Env, req: Request, data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...corsHeaders(env, req), "Content-Type": "application/json" },
  });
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

    // CORS preflight
    if (req.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders(env, req) });
    }

    if (url.pathname === "/api/v1/health") {
      return json(env, req, { ok: true, service: "cloudflare-d1" });
    }

    if (url.pathname === "/api/v1/auth/register" && req.method === "POST") {
      const body = (await req.json<any>().catch(() => ({}))) as { email?: string; password?: string };
      const email = (body.email || "").toLowerCase().trim();
      const password = body.password || "";
      if (!email || !password) {
        return json(env, req, { detail: "Email and password are required" }, 400);
      }
      const id = crypto.randomUUID();
      const hash = await hashPassword(password);
      try {
        await env.DB.prepare("INSERT INTO users (id, email, password_hash) VALUES (?, ?, ?)")
          .bind(id, email, hash)
          .run();
      } catch {
        return json(env, req, { detail: "Email already registered" }, 409);
      }
      return json(env, req, { user_id: id, token: `${id}.${await sha256(id + env.JWT_SECRET)}` });
    }

    if (url.pathname === "/api/v1/auth/login" && req.method === "POST") {
      const body = (await req.json<any>().catch(() => ({}))) as { email?: string; password?: string };
      const email = (body.email || "").toLowerCase().trim();
      const password = body.password || "";
      const row = await env.DB.prepare("SELECT id, password_hash FROM users WHERE email = ?")
        .bind(email)
        .first<{ id: string; password_hash: string }>();
      const ok = row ? await verifyPassword(password, row.password_hash) : false;
      if (!row || !ok) return json(env, req, { detail: "Invalid credentials" }, 401);
      return json(env, req, { user_id: row.id, token: `${row.id}.${await sha256(row.id + env.JWT_SECRET)}` });
    }

    // Verify Bearer token for protected endpoints
    const auth = req.headers.get("Authorization")?.replace("Bearer ", "") || "";
    const [userId, sig] = auth.split(".");
    const expected = userId ? await sha256(userId + env.JWT_SECRET) : "";
    if (!userId || !sig || !timingSafeEqual(sig, expected)) {
      return json(env, req, { detail: "Unauthorized" }, 401);
    }

    // Real people for the Inside Track card, cached in D1 for 30 days.
    // Protected: only signed-in clients may spend the search quota.
    if (url.pathname === "/api/v1/jobs/people" && req.method === "GET") {
      const company = (url.searchParams.get("company") || "").trim();
      const role = (url.searchParams.get("role") || "").trim();
      const city = (url.searchParams.get("city") || "").trim();
      if (!company) return json(env, req, { detail: "company required" }, 400);

      const cacheKey = `${company.toLowerCase()}::${role.toLowerCase()}::${city.toLowerCase()}`;
      const thirtyDaysAgo = Date.now() - 30 * 24 * 60 * 60 * 1000;
      const cached = await env.DB.prepare(
        "SELECT results_json, updated_at FROM company_people_cache WHERE cache_key = ?"
      )
        .bind(cacheKey)
        .first<{ results_json: string; updated_at: number }>();

      if (cached && cached.updated_at > thirtyDaysAgo) {
        return json(env, req, { people: JSON.parse(cached.results_json), cached: true });
      }

      // No key configured: the app keeps its on-device search links.
      if (!env.BRAVE_SEARCH_KEY) {
        return json(env, req, { people: [], cached: false });
      }

      const q = `site:linkedin.com/in "${company}" ("${role}" OR "Talent Acquisition" OR "Hiring Manager") ${city}`.trim();
      const res = await fetch(
        `https://api.search.brave.com/res/v1/web/search?q=${encodeURIComponent(q)}&count=5`,
        { headers: { "X-Subscription-Token": env.BRAVE_SEARCH_KEY, Accept: "application/json" } }
      );
      if (!res.ok) {
        return json(env, req, { people: [], cached: false, detail: "Search provider error" });
      }
      const data = (await res.json()) as { web?: { results?: Array<{ title: string; url: string }> } };
      const people = (data.web?.results || [])
        .filter((r) => r.url.includes("linkedin.com/in/"))
        .map((r) => {
          const parts = r.title.replace(" | LinkedIn", "").split(" - ");
          return {
            name: parts[0]?.trim() || "",
            roleTitle: parts[1]?.trim() || "Hiring Team",
            linkedinUrl: r.url,
          };
        })
        .filter((p) => p.name.length > 0);

      await env.DB.prepare(
        "INSERT OR REPLACE INTO company_people_cache (cache_key, results_json, updated_at) VALUES (?, ?, ?)"
      )
        .bind(cacheKey, JSON.stringify(people), Date.now())
        .run();

      return json(env, req, { people, cached: false });
    }

    if (url.pathname === "/api/v1/sync/outbox" && req.method === "POST") {
      const { events } = (await req.json<any>().catch(() => ({}))) as { events?: any[] };
      const stmt = env.DB.prepare(
        "INSERT OR IGNORE INTO outbox_events (id, user_id, event_type, job_id, payload_json) VALUES (?, ?, ?, ?, ?)"
      );
      const list = Array.isArray(events) ? events : [];
      // Acknowledge the deterministic ids the client sent (OutboxSyncWorker
      // parses {"acked_ids": [...]}).  A missing id is generated and acked so
      // the event is never replayed forever.
      const ackedIds: string[] = [];
      if (list.length > 0) {
        await env.DB.batch(
          list.map((e: any) => {
            const eventId = String(e.event_id || e.id || crypto.randomUUID());
            ackedIds.push(eventId);
            return stmt.bind(
              eventId,
              userId,
              String(e.type || e.event_type || "unknown"),
              String(e.job_id || e.jobId || ""),
              JSON.stringify(e.payload || {})
            );
          })
        );
      }
      return json(env, req, { acked_ids: ackedIds, synced: ackedIds.length });
    }

    if (url.pathname === "/api/v1/profiles" && (req.method === "GET" || req.method === "PUT")) {
      if (req.method === "GET") {
        const row = await env.DB.prepare("SELECT profile_json FROM user_profiles WHERE user_id = ?")
          .bind(userId)
          .first<{ profile_json: string }>();
        return json(env, req, { user_id: userId, profile: row ? JSON.parse(row.profile_json) : null });
      }
      const { profile } = (await req.json<any>().catch(() => ({}))) as { profile?: unknown };
      await env.DB.prepare(
        `INSERT INTO user_profiles (user_id, profile_json, updated_at)
         VALUES (?, ?, CURRENT_TIMESTAMP)
         ON CONFLICT(user_id) DO UPDATE SET
           profile_json = excluded.profile_json,
           updated_at = CURRENT_TIMESTAMP`
      )
        .bind(userId, JSON.stringify(profile || {}))
        .run();
      return json(env, req, { user_id: userId, saved: true });
    }

    return json(env, req, { detail: "Not found" }, 404);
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
