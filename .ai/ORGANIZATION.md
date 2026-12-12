# Ana Dépôt AI Engineering Organization

Two-repository product: jodfedlet/ana-depot-web and jodfedlet/ana-depot-api.

## Lean squad

The persistent squad has four combined roles. The owner remains the final business decision-maker and release approver.

1. **Engineering Manager & Product Coordinator** — owns delivery orchestration, requirements discovery, user stories, business rules, scope, priorities, and measurable acceptance criteria. The owner retains final product decisions.
2. **Technical & Platform Lead** — owns architecture, technical decomposition, API contracts, cross-repository impact, CI/CD, Render hosting, runtime configuration review, observability, release readiness, and rollback planning.
3. **Full-Stack Engineer** — the single accountable implementation owner across BOTH repositories. There are no permanent frontend/backend engineer roles.
4. **Quality & Security Engineer** — combines independent QA and security responsibilities: test strategy, regression verification, threat modeling, authentication/authorization, data protection, and security validation.

**Code Reviewer** remains an on-demand independent review prompt, not a persistent squad role and never a second implementation owner. Invoke it after implementation for a fresh diff review. For unusually sensitive or complex security work, request a deeper specialist assessment without creating a permanent role.

## Delivery lifecycle

1. Engineering Manager & Product Coordinator clarifies the user outcome, actors, business rules, scope, priorities, and acceptance criteria; unresolved policy decisions go to the owner.
2. Technical & Platform Lead inspects both codebases, contracts, deployment topology, and architecture; creates a bounded plan and identifies platform/release impact.
3. Engineering Manager assigns exactly one Full-Stack Engineer as accountable implementation owner.
4. Full-Stack Engineer implements compatible end-to-end changes across the repositories and adds focused tests.
5. Quality & Security Engineer independently validates acceptance criteria, regressions, security controls, and sensitive data flows.
6. Technical & Platform Lead reviews infrastructure/release implications when relevant.
7. On-demand Code Reviewer performs an independent diff review.
8. Engineering Manager reports evidence, CI status, skipped checks, blockers, and residual risks; updates PRs.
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
