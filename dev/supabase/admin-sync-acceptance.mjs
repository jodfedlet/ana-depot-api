#!/usr/bin/env node
/**
 * Acceptance check of the Supabase-managed administrator workflow against a REAL Supabase project and a running Ana Dépôt API (docs/auth.md, "Administrators managed in Supabase").
 * No stand-in, no locally signed token: the token comes from the project's own Auth API. It only READS (sign-in, token refresh, GET on the API); it creates, changes and deletes nothing.
 *
 * You do the Supabase side in the Dashboard (Authentication > Users): create a TEST user, then set its trusted app_metadata to {"roles": ["admin"]} (SQL editor:
 *   update auth.users set raw_app_meta_data = coalesce(raw_app_meta_data,'{}'::jsonb) || '{"roles":["admin"]}'::jsonb where id = '<User UID>';  ). Then run:
 *
 *   TEST_USER_EMAIL=... TEST_USER_PASSWORD=... node dev/supabase/admin-sync-acceptance.mjs [--api http://localhost:8080] [--webhook]
 *
 * The project URL and publishable key come from SUPABASE_URL / SUPABASE_PUBLIC_KEY, or from ../ana-depot-web/.env.local (the same public values the web app uses).
 * --webhook   the Supabase notification trigger and ANA_IDENTITY_SYNC_WEBHOOK_SECRET are configured, so a removed role must stop working IMMEDIATELY, even with the old token.
 *             Without it the documented policy applies: the old token keeps working until it is refreshed (at most its lifetime), the refreshed one does not.
 * Steps: 1 sign in (real) -> 2 the API validates the real JWT and synchronizes -> 3 admin access -> you remove the role in Supabase -> 4 old token -> 5 refresh -> 6 refreshed token
 *        -> 7 the old token cannot bring the role back. Exit code 0 only if every check passed.
 */
import fs from "node:fs";
import path from "node:path";
import readline from "node:readline/promises";
import { fileURLToPath } from "node:url";

const args = process.argv.slice(2);
const opt = (n) => { const i = args.indexOf(`--${n}`); return i >= 0 ? args[i + 1] : undefined; };
const WEBHOOK = args.includes("--webhook");
const API = (opt("api") ?? process.env.API_URL ?? "http://localhost:8080").replace(/\/+$/, "");

const here = path.dirname(fileURLToPath(import.meta.url));
function dotenv(name) {
  try {
    const f = fs.readFileSync(path.resolve(here, "../../../ana-depot-web/.env.local"), "utf8");
    return f.match(new RegExp(`^${name}=(.*)$`, "m"))?.[1]?.trim().replace(/^["']|["']$/g, "");
  } catch { return undefined; }
}
const SB = (process.env.SUPABASE_URL ?? dotenv("NEXT_PUBLIC_SUPABASE_URL") ?? "").replace(/\/+$/, "");
const KEY = process.env.SUPABASE_PUBLIC_KEY ?? dotenv("NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY") ?? "";
const EMAIL = process.env.TEST_USER_EMAIL, PASSWORD = process.env.TEST_USER_PASSWORD;

if (!SB || !KEY || !EMAIL || !PASSWORD) { console.error("Set TEST_USER_EMAIL and TEST_USER_PASSWORD (a TEST user of the Supabase project); SUPABASE_URL / SUPABASE_PUBLIC_KEY default to ../ana-depot-web/.env.local."); process.exit(2); }
if (/^sb_secret_|service_role/i.test(KEY)) { console.error("SUPABASE_PUBLIC_KEY holds a SECRET key: only the publishable key is used here."); process.exit(2); }

let failed = 0;
const check = (name, ok, extra = "") => { if (!ok) failed++; console.log(`${ok ? "PASS" : "FAIL"}  ${name}${extra ? `  [${extra}]` : ""}`); return ok; };
const info = (m) => console.log(`      ${m}`);

/** The payload of a JWT, for DISPLAY only (this script verifies nothing: the API does). Only role-relevant fields are ever printed. */
const claims = (jwt) => JSON.parse(Buffer.from(jwt.split(".")[1], "base64url").toString("utf8"));
const rolesOf = (c) => c.app_metadata?.roles ?? null;

async function auth(grant, body) {
  const r = await fetch(`${SB}/auth/v1/token?grant_type=${grant}`, { method: "POST", headers: { apikey: KEY, "Content-Type": "application/json" }, body: JSON.stringify(body), signal: AbortSignal.timeout(20000) });
  const j = await r.json().catch(() => ({}));
  if (!r.ok || !j.access_token) throw new Error(`Supabase ${grant} answered HTTP ${r.status} (${j.error_code ?? j.error ?? "no detail"})`);
  return j;
}
const api = async (p, token) => (await fetch(`${API}${p}`, { headers: token ? { Authorization: `Bearer ${token}` } : {}, signal: AbortSignal.timeout(20000) }));
const me = async (token) => { const r = await api("/api/v1/me", token); return { status: r.status, body: r.ok ? await r.json() : null }; };

try {
  const ready = await fetch(`${API}/actuator/health/readiness`, { signal: AbortSignal.timeout(10000) }).catch(() => null);
  if (!ready || !ready.ok) { console.error(`The API at ${API} is not ready. Start it first (docs/auth.md, "Local development") against the SAME Supabase project.`); process.exit(2); }

  console.log(`Supabase project ${new URL(SB).hostname.split(".")[0].slice(0, 4)}… (real), API ${API}`);
  // 1. the real sign-in
  const s1 = await auth("password", { email: EMAIL, password: PASSWORD });
  const c1 = claims(s1.access_token);
  check("1. real Supabase sign-in succeeded and returned a JWT", true, `alg/typ from the project, sub ${c1.sub}, lifetime ${c1.exp - c1.iat}s`);
  check("1b. the trusted role is in the real token (app_metadata.roles)", Array.isArray(rolesOf(c1)) && rolesOf(c1).some((r) => String(r).toLowerCase() === "admin"), `roles=${JSON.stringify(rolesOf(c1))}`);
  if (!rolesOf(c1)) info("The token has no roles. Set app_metadata.roles in the Dashboard, then SIGN OUT and IN again (a token carries the roles that existed when it was issued).");

  // 2-3. the API validates it and synchronizes
  const m1 = await me(s1.access_token);
  check("2. the API accepted the real JWT (signature, issuer, audience)", m1.status === 200, `GET /api/v1/me -> ${m1.status}`);
  check("2b. the local account is identified by the Supabase user id", m1.body?.userId === c1.sub);
  check("3. staff membership synchronized: staff=true, role OWNER", m1.body?.staff === true && m1.body?.role === "OWNER", `staff=${m1.body?.staff} role=${m1.body?.role}`);
  const a1 = await api("/api/v1/admin/staff", s1.access_token);
  check("3b. admin functionality is reachable (GET /api/v1/admin/staff)", a1.status === 200, `HTTP ${a1.status}`);

  // the revocation, done by you in Supabase
  console.log("\nNow REMOVE the role in Supabase (Dashboard SQL editor):");
  console.log(`  update auth.users set raw_app_meta_data = raw_app_meta_data - 'roles' where id = '${c1.sub}';`);
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  await rl.question("Press Enter when it is done... ");
  rl.close();

  // 4. the OLD token, unchanged
  const old1 = await api("/api/v1/admin/staff", s1.access_token);
  if (WEBHOOK) check("4. webhook configured: the OLD token no longer works at once", old1.status === 403, `HTTP ${old1.status}`);
  else {
    check("4. no webhook: the OLD token still works (documented delay: until it is refreshed). If this FAILS with 403, the webhook is configured: re-run with --webhook", old1.status === 200, `HTTP ${old1.status}`);
    info(`policy: without the webhook, revocation takes effect when the token is refreshed (at most ${c1.exp - c1.iat}s, the token lifetime)`);
  }

  // 5-6. refresh, and the refreshed token
  const s2 = await auth("refresh_token", { refresh_token: s1.refresh_token });
  const c2 = claims(s2.access_token);
  check("5. real token refresh succeeded; the new token no longer carries the role", !rolesOf(c2) || !rolesOf(c2).some((r) => String(r).toLowerCase() === "admin"), `roles=${JSON.stringify(rolesOf(c2))}`);
  const a2 = await api("/api/v1/admin/staff", s2.access_token);
  const m2 = await me(s2.access_token);
  check("6. the refreshed token gets NO admin access (403) and /me says staff=false", a2.status === 403 && m2.body?.staff === false, `admin HTTP ${a2.status}, staff=${m2.body?.staff}`);

  // 7. the stale token must not bring it back
  const old2 = await api("/api/v1/admin/staff", s1.access_token);
  check("7. after the refresh, the stale token cannot restore the revoked role", old2.status === 403, `HTTP ${old2.status}`);
} catch (e) {
  failed++;
  console.error(`FAIL  ${e.message}`);
}
console.log(failed ? `\n${failed} check(s) FAILED` : "\nall checks passed");
process.exit(failed ? 1 : 0);
