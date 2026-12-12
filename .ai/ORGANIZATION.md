# Ana Dépôt AI Engineering Organization

Two-repository product: jodfedlet/ana-depot-web and jodfedlet/ana-depot-api.

## Roles
- Owner: Product Owner and final approver.
- Primary Claude Code session: Engineering Manager / orchestrator.
- Specialist subagents: Product Owner, Tech Lead, Frontend Engineer (web repo), Backend Engineer (API repo), QA, Security, DevOps, Code Reviewer.
- GitHub: durable delivery record (issues, branches, PRs, CI).
- ChatGPT Ana Dépôt Project: product strategy, requirements discussion, and owner-facing coordination. Approved repository docs remain the technical source of truth.

## Delivery lifecycle
1. Clarify outcome and acceptance criteria.
2. Inspect current code, tests, API contract, and decisions.
3. Produce a bounded plan for non-trivial work.
4. Implement on feature branches; avoid concurrent edits to the same files.
5. Add focused tests without weakening protected regression assertions.
6. Run repository quality gates.
7. Obtain independent QA, security, and code review as appropriate.
8. Open a PR with scope, behavior, tests, risks, and deployment notes.
9. Owner approves merge and production release.

## Platform baseline
- Frontend: React/Vite static SPA hosted on Render.com.
- Backend: Spring Boot API; verify actual deployment topology rather than assuming it.
- Identity and PostgreSQL: Supabase.
- Object storage: separate backend-owned S3-compatible adapter, currently documented as R2. This is not application hosting.
- Do not configure Cloudflare Workers/Pages as application hosts.

## Controls
No production deployment, DNS/custom-domain change, production migration, secret rotation, production setting change, or destructive operation without explicit owner approval. Never expose secrets. Backend authorization and business rules are authoritative. Do not invent policies or API capabilities. Never claim unexecuted tests passed. Never merge or approve for the owner.

## Cross-repository coordination
The API contract in ana-depot-api/docs/api.md is authoritative. Contract changes require coordinated backend/frontend impact analysis, compatibility review, and tests.