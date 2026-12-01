# API container image for DEV (GitHub Container Registry)

Written for: the person who sets up the GitHub repository and the DEV Container App.
Workflow: [`.github/workflows/publish-image-dev.yml`](../../.github/workflows/publish-image-dev.yml) · Image recipe: [`Dockerfile`](../../Dockerfile) · Environment: [`api.dev.env.template`](api.dev.env.template).

This publishes a **private container image** and nothing else. It deploys nothing and creates no cloud resource. The application does not know where it runs: all configuration is environment variables, the image holds no configuration or secret.

```
push to main / manual run
  └─ job "test":  ./mvnw verify (Java 25, Testcontainers: PostgreSQL + MinIO)     red = nothing below runs
  └─ job "image": docker build -> check (non-root, no env/key file) -> docker login ghcr.io (GITHUB_TOKEN) -> docker push :dev-<commit SHA> and :dev
```

## 1. Image name and tags

| | |
|---|---|
| Image | `ghcr.io/jodfedlet/ana-depot-api` (owner = the GitHub account that owns the repository, lower-cased by the workflow; it follows the repository if it moves) |
| `:dev` | the newest publication from `main`. It **moves**. |
| `:dev-<full commit SHA>` | one commit, never moves. The deploy workflow does **not** use this tag. It rolls out `ghcr.io/<owner>/ana-depot-api:<full commit SHA>` (no `dev-` prefix and no `latest`); see [github-actions-dev.md](github-actions-dev.md). |
| Labels | `org.opencontainers.image.source` (the repository: this links the package to it in GitHub) and `…revision` (the commit) |

## 2. GitHub settings required

1. **Actions enabled** for the repository (Settings → Actions → General).
2. **Nothing to change in "Workflow permissions".** The workflow declares its own permissions (`contents: read` for the tests; `contents: read` + `packages: write` for the `image` job only), and job-level permissions override the repository default. If an organization policy forbids `packages: write` for `GITHUB_TOKEN`, the push step fails with `denied`: the policy must allow it.
3. **No secret, no variable, no personal access token** is created or needed for publishing. The workflow signs in with the run's own `GITHUB_TOKEN`, which GitHub issues for the job and revokes when it ends.
4. **Package visibility must be Private.** GitHub creates a user-owned container package **private** on its first publication, but the workflow cannot set or check it. After the first successful run: GitHub → your profile → Packages → `ana-depot-api` → Package settings → confirm *Danger zone → Change visibility* shows **Private**; under *Manage Actions access* confirm the repository has **Write** access (it is linked by the `source` label; if it is not, add it, otherwise the next run cannot push).
5. Only `main` publishes. A manual run from another branch runs the tests, builds and checks the image, and stops before signing in.

## 3. What the workflow checks, and does not

* Runs the existing test suite first (`./mvnw verify`, the Maven version the repository pins). A failing test publishes nothing.
* Builds with the project's JDK (25) and Maven wrapper (3.10.0) in a multi-stage Dockerfile; the runtime image is the JRE only.
* Fails the run if the image runs as root, or if `/app` contains an `.env`, key or certificate file.
* **Does not scan the image for vulnerabilities, sign it, or deploy it.** Deployment is [`deploy-dev.yml`](github-actions-dev.md): that workflow publishes `ghcr.io/<owner>/ana-depot-api:<commit SHA>` and updates `ca-ana-depot-api-dev`. There is no Azure Container Registry in DEV. Both workflows run on a push to `main`. This one also pushes the moving `:dev` tag and does not change Azure. The Container App should run the bare commit SHA from the deploy workflow, not `:dev`.

## 4. Injecting DEV configuration

The image reads configuration only from environment variables (Spring Boot binds `SPRING_DATASOURCE_URL`, `ANA_CORS_ALLOWED_ORIGINS`, … directly; see [`api.dev.env.template`](api.dev.env.template) for the minimum set and [`../staging/api.staging.env.template`](../staging/api.staging.env.template) for everything). Rules:

* Set `SPRING_PROFILES_ACTIVE=dev` (the deploy workflow does it). The profile makes the application **refuse to start** when the database, token verification or a half-configured object store is missing, and turns on staff second-factor and real e-mail unless they are explicitly switched off.
* Values like `SPRING_DATASOURCE_PASSWORD`, `R2_SECRET_ACCESS_KEY` and `ANA_MAIL_SMTP_PASSWORD` go into the platform's **secret store** and are referenced from the environment (Container Apps: *secrets* + environment variable `secretref:`). The Dockerfile never receives them as build arguments.
* The service-role key of Supabase is **not used by this application** and must not be configured anywhere.

## 5. Probes and shutdown

| | |
|---|---|
| Liveness | `GET /actuator/health/liveness`, port 8080. Never depends on the database (a database outage must not restart the container). |
| Readiness | `GET /actuator/health/readiness`, port 8080. Needs the database. |
| Startup | Use a **startup probe on the liveness path with a window of at least 180 s** (periods × failure threshold): the JVM starts in 18 s on 2 vCPU but took 61–102 s on 1 and ½ vCPU in the team's measurements (`../staging/hosted-verification-report.md`). |
| Answer | Public, status only, no details (`management.endpoint.health.show-details=never` in `prod`). |
| Shutdown | `server.shutdown=graceful`. On SIGTERM the JVM (PID 1) stops accepting requests and finishes the ones in flight for `SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE` (30 s by default; the DEV template sets 25 s so it ends before Container Apps' default 30 s termination grace period). |

## 6. How Azure Container Apps authenticates to the private package

`GITHUB_TOKEN` **cannot** be used for this: it exists only while a workflow job runs and is scoped to that run. Container Apps pulls from a private non-Azure registry with a **username and password** stored as a secret of the app. For GHCR the password is a **GitHub personal access token (classic) with only the `read:packages` scope** (as of this writing GitHub's fine-grained tokens cannot read container packages: check the current GitHub documentation before creating one). It is the one credential in this setup that cannot be avoided, so:

* Create it once, with **only `read:packages`**, on the account that owns the package (or a dedicated machine user that has been given read access to it). No `write:packages`, no `repo`.
* Give it an expiry and put the renewal date in the team calendar: an expired token makes the *next* revision fail to pull, not the running one.
* Store it only in the Container App (the command below stores it as an app secret). It is never committed, never placed in a GitHub secret of this repository and never used by the workflow.

```bash
# Run by the operator, not by CI. Reads the token without echoing it or leaving it in the shell history.
read -rs GHCR_PULL_TOKEN
az containerapp registry set \
  --name ca-ana-depot-api-dev --resource-group rg-ana-depot-dev \
  --server ghcr.io --username <github-username> --password "${GHCR_PULL_TOKEN}"
unset GHCR_PULL_TOKEN

# deploy-dev.yml rolls out the bare commit SHA (not :dev and not :dev-<sha>).
# Use :dev-<sha> only when the image came from publish-image-dev.yml and the deploy workflow has not run.
az containerapp update --name ca-ana-depot-api-dev --resource-group rg-ana-depot-dev \
  --image ghcr.io/jodfedlet/ana-depot-api:<full-commit-sha>
```

DEV does not use Azure Container Registry (it would be a recurring cost). Publishing still uses the short-lived `GITHUB_TOKEN`. Pulling from the private package uses the read credential above, stored only as a Container App secret. The deploy workflow's resource names, OIDC setup and rollback are in [`github-actions-dev.md`](github-actions-dev.md).

## 7. Validation

Done in this repository, on a developer machine (Docker 29.9.2):

* **Build:** `docker build` of the Dockerfile succeeds (3 min 39 s cold; image 693 MB; JDK 25 and the Maven 3.10.0 wrapper in the build stage, JRE 25 in the runtime stage).
* **Contents:** the process and the image's user are uid 10001 (not root); `/app` holds only `app.jar` and `lib/`; there is no `.env`, key or certificate file; the image's own environment is only the JVM flags (no credential, no URL).
* **Run:** started with `SPRING_PROFILES_ACTIVE=prod` against a throwaway PostgreSQL 17 on a private Docker network, with every value passed as an environment variable. Flyway applied all 23 migrations to the empty database; `/actuator/health/readiness` and `/actuator/health/liveness` answered `{"status":"UP"}` after about 32 s on this machine; an anonymous call to `/api/v1/admin/reservations` and to `/actuator/env` answered 401.
* **Shutdown:** `docker stop` (SIGTERM) logged "Commencing graceful shutdown", "Graceful shutdown complete", closed the connection pool, and the process exited with code 143 (128 + SIGTERM, the normal code for a JVM stopped by a signal) in under a second with no request in flight.
* **Tests:** `mvn test` results are in the final report of the change that added this file.
* Not verifiable from the repository, and therefore **not verified**: the push to GHCR and the package's visibility (needs the workflow to run on GitHub), the token scope, and the Container App pulling the image and passing its probes.

## 8. Troubleshooting

| Symptom | Cause and fix |
|---|---|
| Push step: `denied: permission_denied: write_package` | The repository lacks Write access to an existing package (section 2.4), or a policy forbids `packages: write` for `GITHUB_TOKEN`. |
| Push step: `unauthorized` | The `Sign in to GHCR` step was skipped: the run is not on `main`. |
| Container App: `ImagePullBackOff` / `unauthorized` | The pull token expired, lacks `read:packages`, or its account cannot read the package. Run `az containerapp registry set` again. |
| Container App never becomes ready | Look at the container log: the `prod` profile stops with one message naming what is missing ("Production configuration is incomplete: …"). Then check the startup-probe window (section 5). |
| New push, same behaviour | The app still runs the previous image: it points at `:dev`. Use the `dev-<sha>` tag. |
