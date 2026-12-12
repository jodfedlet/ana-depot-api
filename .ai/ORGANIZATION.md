# Ana Dépôt AI Engineering Organization

Two-repository product: jodfedlet/ana-depot-web and jodfedlet/ana-depot-api.

## Team model
- Owner: Product Owner and final business decision-maker / release approver.
- Engineering Manager: primary Claude Code session; coordinates delivery and delegates work.
- Product Owner agent: turns business goals into precise stories, rules, and acceptance criteria.
- Tech Lead agent: architecture, technical decomposition, API contracts, and cross-repository impact.
- Full-Stack Engineer agent: one implementation owner for end-to-end changes across BOTH repositories. There are no permanent frontend/backend engineer roles.
- QA Engineer: independent test strategy, regression analysis, and verification.
- Security Engineer: threat modeling, authn/authz review, data protection, and security validation.
- DevOps Engineer: Render hosting, CI/CD, environments, observability, release readiness, and rollback.
- Code Reviewer: independent review gate, invoked after implementation; not a second implementation owner.

Keep the squad lean. The Full-Stack Engineer is the default implementation agent. The Tech Lead may recommend temporary parallel specialist analysis for unusually large or isolated tasks, but do not create permanent frontend/backend silos or duplicate ownership.

## Delivery lifecycle
1. Product Owner clarifies user outcome, business rules, and acceptance criteria.
2. Tech Lead inspects both codebases/contracts and creates a bounded implementation plan.
3. Engineering Manager assigns one Full-Stack Engineer as accountable implementation owner.
4. Full-Stack Engineer inspects both repositories for cross-boundary changes, implements compatible API/UI behavior, and adds focused tests.
5. QA validates acceptance criteria and regressions independently.
6. Security reviews sensitive changes; DevOps reviews infrastructure/release impact when relevant.
7. Code Reviewer performs an independent diff review.
8. Engineering Manager reports evidence, unresolved risks, and CI status; open/update PRs.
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