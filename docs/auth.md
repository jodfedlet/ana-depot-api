# Authentication and authorization boundary

**Supabase Auth is the identity provider** (confirmed). The backend verifies Supabase access tokens; it never sees passwords, never creates sessions and never holds the
Supabase service-role key. Supabase-specific code lives only in `infra.security` (`SupabaseJwtDecoders`); `core` knows nothing about Supabase — it receives an `Actor(kind, userId)`.

## Separate things (do not conflate them)
| Concept | Where it lives | Meaning |
|---|---|---|
| **Supabase user identity** | Supabase `auth.users`; the token `sub` (UUID) | *Who* is calling. Proven by a signed token. |
| **Ana Dépôt customer profile** | `customers` (`auth_user_id` links it to the identity) | Contact details and reservation history. Optional: guests have no identity and no account. |
| **Account settings** | `user_accounts` (`auth_user_id` is the primary key, no foreign key to the identity provider) | Status (`ACTIVE` or `SUSPENDED`), preferred currency/locale, and what the provider told us: current address, display name, `onboarded_at` (V24). Created automatically at the first authenticated request. |
| **Staff membership** | `staff_members(user_id, active, …)` | *Whether* this identity works for the store. Only this table makes someone staff. |
| **Store permissions** | `staff_members.role` | `OWNER`, `MANAGER` or `STAFF`, read on every request. See "Roles". |

Authentication ≠ authorization: a valid token says who you are, not what you may do. **Not every authenticated user is staff.**

## Token validation (every request with a bearer token)
`SupabaseJwtDecoders.fromIssuer(issuer, audience)` — Spring Security resource server + Nimbus:
* signature verified against the project's published keys at `<issuer>/.well-known/jwks.json` (algorithms **ES256, RS256** only; `none`/HMAC refused);
* `iss` must equal `ana.security.jwt-issuer` (`https://<project-ref>.supabase.co/auth/v1`); `aud` must contain `ana.security.jwt-audience` (default `authenticated`);
* `exp`/`nbf` checked (default 60 s skew); `sub` must be a UUID;
* any failure → **401** with a generic problem body (the reason is never disclosed). With **no issuer configured the decoder rejects every token** (fail closed); public catalog reads still work.
Then `StaffAuthoritiesConverter` builds the authentication. A row in `user_accounts` with status `SUSPENDED` gets **only** `ACCOUNT_SUSPENDED` (no `AUTHENTICATED`, no staff). Everyone else with a valid token gets `AUTHENTICATED`; `STAFF` is added **only if an active `staff_members` row exists for `sub`**
(a primary-key lookup per request). `role`, `app_metadata`, `user_metadata`, `roles`, `is_admin`… in the token are **ignored** (user-editable metadata can never grant access — tested).

## Access rules (`SecurityConfig`, deny by default)
| Path | Rule |
|---|---|
| `/actuator/health/**`, `GET /api/v1/products/**`, `GET /api/v1/categories/**` | public (browsing needs no account) |
| `GET /api/v1/me` | authenticated, **including a suspended account** (so the interface can explain; the answer grants nothing) |
| `/api/v1/me/**` (everything else) | `AUTHENTICATED` (a suspended token is **403** `account_suspended`) |
| `/api/v1/admin/**`, `/actuator/metrics/**` | `STAFF` (403 for a customer, 401 without token) |
| anything else | denied (401 anonymous / 403 authenticated) |
Guest reservation submit/tracking will be added as **public** endpoints with their own rate limits (guest reservations stay possible); they are never gated on authentication.
Sessions: stateless, no cookies on the API, CSRF disabled for that reason.

## What the backend needs from an authenticated request
`Authorization: Bearer <access_token>`; from the verified token: `sub` (user id), `email` (informational). Recorded wherever a person acts: payments, ledger entries, stock
movements, status history, audit events (`recorded_by`/`actor_user_id` = `sub`), plus the correlation id.

## `GET /api/v1/me` (the application context)
`200` with `userId`, `email`, `emailVerified`, `staff`, `mfaRequired`, `mfaRecovered`, `role`, `roles` (the same role as a list), `permissions`, `customerProfileId`, `accountStatus` (`ACTIVE` or `SUSPENDED`),
`profile` (`displayName`, `firstName`, `lastName`, `avatarUrl`, `complete`), `preferences` (`currency` `HTG`|`USD`|null, `locale` `fr`|`ht`|null) and `capabilities`. `401` without a valid token.

Identity (`userId`, `email`) comes from the verified token. Staff, role and permissions come from `staff_members`. Status and preferences come from `user_accounts` (no row = `ACTIVE`, both preferences null).
`profile.complete` is true only when a customer record exists; the display name is then that record's name. Before a profile exists, `displayName` and `avatarUrl` may be taken from the token's `user_metadata` **for display only**.
An avatar is returned only as `https` with no user-info and no port, and only when the host is in `ana.account.avatar-hosts` (default `lh3.googleusercontent.com`, `avatars.githubusercontent.com`, `cdn.discordapp.com`).

`capabilities` is what the interface may offer, derived from the same facts the endpoints check: `RESERVE`, `OWN_RESERVATIONS`, `EDIT_PROFILE`, `EDIT_PREFERENCES` for an active account; `ADMINISTRATION` when staff; `COMPLETE_STAFF_MFA` when the second factor is still required; **empty when suspended** (and `staff` is false). Offering a capability is not permission.

The frontend must treat this as **display guidance only**: every protected endpoint re-checks on the server. A failed or unreadable context must not be treated as access. `emailVerified` is informational; it never grants anything.

`PUT /api/v1/me/preferences` body `{ "currency": "HTG"|"USD"|null, "locale": "fr"|"ht"|null }` stores those two fields and returns `{ currency, locale }`. Any other field in the body (including a status) is ignored. An unsupported value is `422` with a field error `unsupported`. A suspended account gets `403 account_suspended`.

A suspended token is also refused on `POST /api/v1/reservations` (`403 account_suspended`). A request **with no token** is still a guest reservation. An owner sets the status with `PUT /api/v1/admin/customers/{id}/account-status` (see [api.md](api.md)).

## Store Owner Setup
There is **no first-administrator variable, no start-up provisioning and no local step**: the first administrator is a Supabase user whose trusted `app_metadata.roles` contains `admin` (see "Administrators managed in Supabase" below). The owner-facing guide is [README, section 6](../../ana-depot-web/README.md#6-store-owner-setup) in `ana-depot-web`; this section is the operator's reference for what the API does.

* **What makes someone staff.** Only the TRUSTED role list of a *verified* token (`app_metadata.roles`, read by `IdentityRoles`), applied by `AuthenticatedUserSynchronizer` → `UserSynchronizer` → `IdentityAccessSync` on every authenticated request, **before** the staff lookup of `StaffAuthoritiesConverter`. The first request of a user with `admin` creates their account row and an active, identity-managed **OWNER** membership (audit event `STAFF_GRANTED_BY_IDENTITY`). Nothing else grants staff: not registration, not user metadata, not a value sent by the browser. There is no endpoint, page or console that provisions anyone (an unauthenticated one would be a privilege-escalation path).
* **`admin` = the Owner role, nothing more.** It is the top permission set of the fixed roles (D14: `OWNER` / `MANAGER` / `STAFF`); it does not transfer any business-data ownership, and the application has no separate "platform administrator" role to map to.
* **Removal.** Removing the role withdraws an identity-managed membership with the person's next token (or at once through the webhook); a token issued before the newest decision never undoes it. Memberships created in this application (Team page invitations) are never changed by the identity provider, by design; the Team page owns them.
* **Production profile** requires a second factor for staff (`ANA_STAFF_REQUIRE_MFA` defaults to true): the first administrator enrols TOTP at first sign-in, so the hosted Supabase project needs TOTP enabled first (see below).
* **Log lines to look for:** `User and role synchronization with the sign-in provider is active` at start (if it is missing the running build is older than this feature: restart it), and `Synchronizing user <id> failed: …` when a synchronization fails (the request then proceeds with what the staff table says: no access is granted).

### Providing the first administrator
1. The person signs up on the storefront (or you create them in Supabase Auth). This creates **no** privileges.
2. Give the user `app_metadata.roles = ["admin"]` in the Supabase project (next section).
3. They sign in and open `/admin`. That is all: no deployment, variable, SQL or restart.
4. Further staff: set `manager`/`staff` roles the same way, or a team member opens **Administration > Équipe**, creates an **invitation code** (shown once, stored only as a SHA-256 hash, valid `ana.staff.invitation-days`, default 7) and gives it to the colleague, who creates an account (or signs in) and redeems it at `/{locale}/account/join-team` (`POST /api/v1/me/staff-invitation`). The grant goes to the redeemer's own verified token subject: no e-mail address typed by anyone is trusted.
   Members can be deactivated and reactivated (`PUT /api/v1/admin/staff/{userId}`; effective on the next request). Nobody can change their own access and the last active member cannot be removed. Every step is audited.
No default admin account exists anywhere, and there is no way to become staff without a trusted role at the identity provider or a code from a current member.

## Administrators managed in Supabase (role synchronization)

Written for the store owner. You can make someone an administrator, or remove them, **from your Supabase project**; the store's API follows. This is **always on**: there is no switch and no variable to set. Invitation codes on the Team page still work and are never overruled by this.

**The workflow:** an administrator creates the user in Supabase Auth and sets `app_metadata.roles`; the user signs in to Ana Dépôt; on that first request the API creates the local account (`user_accounts`: immutable user id, current address, display name), creates the staff membership for the role, queues the welcome e-mail once, and the person has their permissions. Every later request re-synchronizes (address changes follow the same account; role additions, changes and removals converge). One service, `UserSynchronizer`, does this for the sign-in and any future administrative workflow. The synchronization is transactional per person, serialized on the account row and retried once on a first-login race, so simultaneous sign-ins create one account and one welcome. An address that Supabase reports as **not verified** is synchronized but welcomed only after it is verified. No local password or second authentication system exists.

### Two systems, two jobs

| | Supabase | Ana Dépôt API |
|---|---|---|
| Knows | *Who* the person is (e-mail, password, sign-in methods) and a **trusted role list** you set for them | What each staff role is **allowed to do**, the team list, the audit trail |
| Decides | Whether the person may sign in at all (banned/deleted users cannot) | Every administration request, **on every call**, from its own `staff_members` table |
| The role list means | "this person *should* be Owner / Manager / Staff" | It is copied into the staff table and then enforced; the permissions of each role live only in the API |

The role list is `app_metadata.roles`. `app_metadata` can only be changed by you, from the Supabase dashboard or with the project's service key; **the person can never edit it**. `user_metadata`, which the person *can* edit, is never read for this.

| Value in `roles` | Becomes | Can do |
|---|---|---|
| `"admin"` (or `"owner"`) | **Owner** | everything, including team and settings |
| `"manager"` | Manager | reservations, payments, stock, catalog, customers, reports |
| `"staff"` | Staff | reservations, cash payments, stock view, customers view |

Names are case-insensitive; unknown names are ignored; if several are present the strongest role wins. See "Roles (D14)" below for the exact permissions.

### Set-up (once)

1. **Optional, for immediate removal:** choose a webhook secret of at least 32 random characters, for example `openssl rand -hex 32`, and put it in the API's secret store as `ANA_IDENTITY_SYNC_WEBHOOK_SECRET`. It is a secret, not a switch. Without it the webhook is off (404) and role changes are applied when the person's token next carries them (see "How the API applies it"). Steps 2-3 apply only if you set it.
2. **Create the same secret in Supabase Vault**: dashboard → SQL Editor → `select vault.create_secret('<the same secret>', 'ana_webhook_secret');`
3. **Run the notification script** [`docs/supabase/ana-role-sync.sql`](supabase/ana-role-sync.sql) in the SQL Editor after replacing `__API_URL__` with the API's public `https` address. It installs one trigger that sends the API only the user id, the role list, the ban and deletion state and the time of the change. (Supabase's built-in *Database Webhooks* screen also works but sends the **whole** user row, including the password hash and the confirmation and recovery tokens, to the API; the script exists to avoid that.)
4. **Keep the access-token lifetime at one hour or less** (Authentication → Sessions). It is the longest a *missed* notification can leave things stale (see below).

### Make someone an administrator

1. **Find or create the user.** Dashboard → Authentication → Users. Either the person signs up on the store like any customer and appears in the list, or you click *Add user* and create them. Copy their **User UID**.
2. **Give them the role.** In the SQL Editor:
   ```sql
   update auth.users
   set raw_app_meta_data = coalesce(raw_app_meta_data, '{}'::jsonb) || '{"roles": ["admin"]}'::jsonb
   where id = '<User UID>';
   ```
   (Use `"manager"` or `"staff"` for the smaller roles. Some versions of the dashboard also let you edit a user's app metadata directly; the SQL above works on every project. The dashboard labels were not checked against a hosted project.)
3. **That is all.** The script sends the change to the API within seconds. The person signs in (or just reloads the administration): the API shows the administration to them. If second-factor sign-in is required in production, they enrol an authenticator app first, exactly as before.

### Remove administrator access

```sql
update auth.users
set raw_app_meta_data = raw_app_meta_data - 'roles'
where id = '<User UID>';
```

The API withdraws their access **immediately**, even though they may hold a sign-in token that still says "admin" for up to an hour: the API no longer finds them in its staff table, and an older token can never put them back. Their open administration page notices on its next action and moves them to the sign-in or access-denied screen. To stop a person completely, ban or delete them in Supabase (Authentication → Users): the API removes their staff access whoever created it and suspends their application account; un-banning restores the account, and the administrator role only for people whose access comes from Supabase.

### How the API applies it

* **Notification (fast path).** The trigger calls `POST /api/v1/webhooks/supabase/auth` with the header `X-Webhook-Secret`. The API compares the secret in constant time (wrong or missing: 401; not configured: 404), then converges its staff record to what Supabase says. Delivering the same message twice changes nothing; an older message arriving after a newer one is ignored (`STALE`); a partial or malformed message changes nothing (400).
* **Synchronization on every request (always on).** Every authenticated request carries a Supabase token that the API has *verified* (signature, issuer, audience, expiry, subject). Its `app_metadata.roles` is applied to the staff table before access is decided. A **missed** notification therefore heals itself: a role granted but never announced is picked up at the person's next request; a role removed but never announced is withdrawn as soon as their token refreshes (at most the token lifetime, one hour by default).
* **Who owns which row.** Staff the API created itself (the first administrator, invitation codes, the Team page) are never changed by Supabase roles. Staff that Supabase's role list created are shown on the Team page as managed by Supabase and **cannot be edited there** (the API answers `managed_by_identity_provider`): change the role in Supabase.
* **Disabled or deleted users** lose staff access (of either kind) and their account is suspended by the system; a suspension a team member made is never lifted by Supabase.
* Everything is audited (`STAFF_GRANTED_BY_IDENTITY`, `STAFF_ROLE_CHANGED_BY_IDENTITY`, `STAFF_REVOKED_BY_IDENTITY`); the audit records user ids, roles and reasons, never e-mail addresses or metadata.

### Checking it against your real Supabase project

`dev/supabase/admin-sync-acceptance.mjs` runs the whole workflow against the REAL project and a running API (no stand-in, no locally signed token): it signs a TEST user in through Supabase Auth, sends the real JWT to the API, checks the local account and the OWNER membership, waits while you remove the role in Supabase, then checks the old token, a real token refresh, the refreshed token, and that the stale token cannot restore the role. It only reads. Create a test user and give it the role as described above, start the API against the same project (`SUPABASE_URL` set, `SPRING_PROFILES_ACTIVE=local`), then:

```bash
TEST_USER_EMAIL=... TEST_USER_PASSWORD=... node dev/supabase/admin-sync-acceptance.mjs [--api http://localhost:8080] [--webhook]
```
A person who was already signed in when you assigned the role holds a token issued before it: they sign out and in (or wait for the refresh) to receive the role. With the webhook configured, a grant or a removal is applied at once; the script's `--webhook` flag then expects the old token to stop working immediately.

### Troubleshooting

| Symptom | Check |
|---|---|
| Role set, but the person still sees "not authorised" | Is the value exactly `{"roles": ["admin"]}` under **`app_metadata`** (not `user_metadata`)? Was the **User UID** the right user? They may need to reload after the notification; a token issued before the role was set is fine, the notification already told the API. |
| Webhook returns 404 | The secret is empty or shorter than 32 characters. The API log says so at start-up. |
| Webhook returns 401 | The Vault secret and `ANA_IDENTITY_SYNC_WEBHOOK_SECRET` differ (watch for spaces and line breaks). |
| Webhook returns 400 `app_metadata_missing` | The script was modified and no longer sends `raw_app_meta_data`. Re-run `ana-role-sync.sql`. |
| Nothing arrives at all | In the SQL Editor: `select status_code, error_msg from net._http_response order by id desc limit 5;` shows what Supabase got back (a wrong `__API_URL__` shows here). Meanwhile the person's next sign-in refresh applies the role anyway. |
| A removed administrator can still work | Hardly possible while the notification arrives; if it does not, access ends when their token refreshes (at most one hour). To end it now, remove them on the Team page (only possible for staff the API created) or ban the user in Supabase and check the webhook. |
| The Team page refuses to change someone | They are managed by Supabase (`managed_by_identity_provider`). Change their role list in Supabase. |
| Locked out: no administrator can sign in | Set `roles` on your own user as above. If the API itself is unreachable, nothing can be done from the database side that is not a manual change: fix the API first. |

**Not verified:** on a hosted Supabase project (delivery from the hosted database, Vault availability, the dashboard's own screens, token lifetime and refresh behaviour) and over TLS. Verified locally: a real GoTrue access token carries `app_metadata.roles`, and the script's payload (with `event_at`) was received for insert, role change, ban, un-ban and delete; the API behaviour is covered by `IdentityRoleSyncIntegrationTest`, `IdentityRoleSyncDefaultIntegrationTest` (no flag; `user_metadata`, headers and bodies ignored; unknown names grant nothing) and `IdentityRolesTest`, with tokens signed by a locally generated key, which proves our enforcement and not Supabase's issuing.

## Roles (D14, approved)
Membership carries one of three fixed roles in `staff_members.role` (`OWNER`, `MANAGER`, `STAFF`; V17: every pre-existing member became OWNER). The role is read from OUR table on every request (never from a token claim) and turned into `STAFF_ROLE_<role>` plus one `PERM_<permission>` authority per permission; `AdminAccessRules` is the single table of endpoint -> permission (unlisted admin endpoints are owner-only) and `docs/api.md` ("Roles and permissions") shows it. Invitations carry the role to grant. The last active OWNER cannot be removed or demoted; nobody changes their own access or role. `/api/v1/me` returns `role` and `permissions` so the web only decides what to show.

## Staff second factor (MFA)
`ana.staff.require-mfa` (env `ANA_STAFF_REQUIRE_MFA`, default **false**; recommended **true** in production, decision D15). When on, an active staff member whose access token does not carry the signed claim `aal=aal2` (Supabase sets it after a TOTP code was verified) is **not** staff for that session: `/me` answers `staff:false, mfaRequired:true` and `/admin/**` answers `403 mfa_required`. The web then shows only the TOTP enrol/verify step (Supabase Auth MFA, browser side with the public key). The claim is part of the signed token, so `user_metadata`/`app_metadata` can never fake it (tested). Customers are never asked. The hosted Supabase project must have TOTP enabled (Authentication > Multi-factor); the local stack has it on (`dev/supabase/config.toml`).
Verified: `StaffMfaApiIntegrationTest` (claim handling with locally signed tokens) and the real-stack browser suite `npm run e2e:team` in `ana-depot-web` (real GoTrue enrolment, real `aal2` tokens). NOT verified: a hosted Supabase project.

## Staff invitations and second factor: lifecycle, concurrency, recovery
* **Invitation lifecycle:** PENDING -> ACCEPTED (one redeemer) | REVOKED (by a member) | EXPIRED (`ana.staff.invitation-days`, default 7; expiry is evaluated at redemption, tested with a controllable clock in `StaffServiceImplTest`). Every unusable code answers the same `404 invitation_invalid` (no oracle for "used" vs "expired" vs "never existed").
* **One-time code security:** 24 characters from a 30-symbol unambiguous alphabet (about 117 bits), `SecureRandom`, shown once, stored only as SHA-256, never logged or audited, redeemed over `POST /me/staff-invitation` rate-limited to 5 per 10 minutes per account; the web carries it in the URL fragment and removes it from the address bar on use.
* **Concurrent redemption:** the invitation row is locked (`SELECT ... FOR UPDATE`) while it is redeemed, so two people redeeming the same code at the same instant produce exactly one success (`StaffManagementApiIntegrationTest.simultaneousRedemptionsOfOneCodeGrantExactlyOneMember`); concurrent removals lock all active members, so the last active member can never be removed (`lockActiveMembers`).
* **Removal and restoration:** immediate on the next request (membership is read from our table each time); restoring needs no new code; an audit event records who and when.
* **MFA enrolment and enforcement:** see "Staff second factor"; enforcement is explicit configuration (`ANA_STAFF_REQUIRE_MFA`), tested at the API (`StaffMfaApiIntegrationTest`) and in a real browser (`e2e:team`).
* **Recovery codes (D15, approved) - read this before enforcing MFA in production:** each member makes 10 one-time codes while signed in with the second factor (administration > account menu > account security). They are shown once, stored only as member-bound SHA-256 hashes (about 78 bits each), consumed once, rate limited (5 attempts per 15 min per account) and every use is audited without the code. Redeeming one on the verification screen ("I lost my authenticator") lets THAT sign-in session use the administration for `ANA_STAFF_RECOVERY_SESSION_TTL` (default 4 h, never longer than the session; a banner says so); it does not remove the lost factor. Supabase will not let a member enrol a new factor while a verified one exists without `aal2`, and the application deliberately has no service-role key, so the operator step below is still needed to restore a normal sign-in. The Team page shows how many codes each member has, so you can see who is not ready before enforcing. **Production:** `ANA_STAFF_REQUIRE_MFA` defaults to true in the `prod` profile (start-up logs an error if it is turned off); the hosted Supabase project must have TOTP enabled; enrol at least two members and make their codes before the first production sign-in.
* **Lost device without a code (operator path):** Supabase TOTP has no recovery codes of its own. A member who loses the device is locked out of the administration until an operator removes their factor in the Supabase dashboard (or the Admin API with the service-role key, which this application never holds) and they enrol again. If every member is locked out, only that operator path helps, and the bootstrap variable cannot re-grant once staff exist. Operational rules: enrol at least two people before enforcing; never remove the last Owner; keep the operator procedure written down. **Not verified on a hosted Supabase project** (the hosted dashboard's factor-removal screen and MFA rate limits must be checked on the staging project).

## Session behavior and revocation
Access tokens are verified **offline** (no call to Supabase per request). A revoked/signed-out session therefore stops working when its access token expires (Supabase default lifetime
is short, typically 1 hour; keep it short). Staff removal is **immediate** because membership is read from our table each request. If instant token revocation is ever required, add a token
deny-list keyed by `jti`/session id — not built.

## Environment
| Variable | Where | Notes |
|---|---|---|
| `SUPABASE_URL` | backend | project URL; when `SUPABASE_JWT_ISSUER` is empty the issuer is `<SUPABASE_URL>/auth/v1` |
| `SUPABASE_JWT_ISSUER` | backend | `https://<project-ref>.supabase.co/auth/v1` (wins over `SUPABASE_URL`) |
| `SUPABASE_JWKS_URL` | backend, optional | where the signing keys are fetched from; default `<issuer>/.well-known/jwks.json`. The `iss` claim is still checked against the issuer, whatever the key URL (tested) |
| `SUPABASE_JWT_AUDIENCE` | backend | default `authenticated` |
| `ANA_IDENTITY_SYNC_WEBHOOK_SECRET` | backend, secret, optional | at least 32 characters; the value of the `X-Webhook-Secret` header the Supabase trigger sends; empty = webhook off (404). Role synchronization itself has no variable: it is always on |
| `ANA_STAFF_REQUIRE_MFA` | backend | `true` = staff need a session with a verified second factor (default `false`; D15) |
| `ANA_STAFF_INVITATION_DAYS` | backend | validity of a team invitation code (default 7) |
| `NEXT_PUBLIC_SUPABASE_URL`, `NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY` | frontend (public, build time) | Supabase browser client configuration; the publishable key is public by design |
| `NEXT_PUBLIC_API_BASE_URL` | frontend (public, build time) | Spring Boot API origin used by direct browser requests; it contains no credentials or `/api/v1` suffix |
| `ANA_CORS_ALLOWED_ORIGINS` | backend | exact storefront origins permitted for browser API requests |
The frontend calls Spring Boot directly from the browser; the Next.js server has no business API URL or server-side Spring requests. Configure the API CORS allow-list and the storefront's CSP for each build environment.
The **service-role key is not used by the backend and must never reach a browser**; if a server-side admin operation ever needs it, it is a server-only secret in the deployment secret store.
Legacy Supabase projects that sign tokens with a shared HS256 secret are **not supported** (they would put a symmetric secret in the backend); use asymmetric signing keys.
Never commit real values: `.env.example` has placeholders only.

## Local development
Run the backend with `SUPABASE_URL` (or `SUPABASE_JWT_ISSUER`) of a Supabase project (a free project is enough), or of the local stack ([local-supabase.md](local-supabase.md); then `SUPABASE_JWKS_URL` may point to the stack's JWKS), or leave both empty to work only with public endpoints.
The database connection is provider-neutral ([database-providers.md](database-providers.md)): Supabase Auth works with any standard PostgreSQL host; Supabase-hosted PostgreSQL specifics are in [supabase-database.md](supabase-database.md).

## Testing honesty
* `SecurityIntegrationTest` exercises the **real filter chain and real validation rules** with tokens signed by a **locally generated RSA key** (`SupabaseJwtDecoders.fromPublicKey`).
  It proves: missing/garbage/expired/wrong-issuer/wrong-audience/forged-signature/`alg=none`/non-UUID-subject tokens are rejected; customers are not staff; staff comes only from the table; metadata claims grant nothing; deactivation is immediate; deny-by-default; the fail-closed decoder.
* **No test talks to a real Supabase project**, so these are *not* Supabase integration tests: JWKS fetching/caching and Supabase's real token shape are verified only by code review and by running against a real project (the first thing to do when a project exists).
* `IdentityRoleSyncIntegrationTest` / `IdentityRoleSyncDefaultIntegrationTest` cover the synchronization rules (grant on first request, change, removal, stale tokens, locally created members).
