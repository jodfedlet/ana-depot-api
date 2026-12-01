# Deploying the API to Azure (dev) with GitHub Actions

Workflow: [`.github/workflows/deploy-dev.yml`](../../.github/workflows/deploy-dev.yml).

DEV does **not** use Azure Container Registry. The image is published to GitHub Container Registry and run on the existing Azure Container App. The frontend stays on Cloudflare; this workflow does not touch it. The database, authentication and object storage stay on the existing Supabase DEV project and are injected into the Container App as environment variables and secrets ([`api.dev.env.template`](api.dev.env.template)). Nothing in the workflow creates an Azure resource, and nothing here changes production.

| | |
|---|---|
| Resource group | `rg-ana-depot-dev` |
| Container App | `ca-ana-depot-api-dev` |
| Region | East US (`eastus`) |
| Registry | `ghcr.io/<github-owner>/ana-depot-api` (owner lower-cased; for this repository, `ghcr.io/jodfedlet/ana-depot-api`) |
| Deployed tag | the full git commit SHA. Never `latest`, never the moving `:dev` tag |
| Azure login | GitHub Actions OIDC (Microsoft Entra federated credential). No client secret |
| Image push | the job's `GITHUB_TOKEN`, permission `packages: write` |
| Image pull | a dedicated GitHub `read:packages` credential, stored only as a Container App secret |

```
push to main / manual run on main
  └─ job "test":   ./mvnw verify (Java version read from pom.xml; today 25)     red = nothing below runs
  └─ job "deploy": confirm the Container App already exists and already has a ghcr.io pull secret
                   -> docker build -> docker login ghcr.io (GITHUB_TOKEN) -> docker push :<commit SHA>
                   -> az containerapp update --image ...
                   -> wait until that revision is Running -> GET /actuator/health/readiness on that revision
```

* Only `main` deploys (`if: github.ref == 'refs/heads/main'`). A manual run from another branch runs the tests and stops. The federated credential accepts only `main`, so a stolen token from another ref cannot deploy either.
* Only the **image** changes. Environment variables, secrets, ingress, scale and probes stay as configured in Azure.
* One deployment at a time (`concurrency: deploy-dev`, `cancel-in-progress: false`). A push during a rollout waits.
* Third-party actions are pinned to commit SHAs (`actions/checkout` v4.2.2, `actions/setup-java` v4.7.1, `azure/login` v2.3.0).
* [`publish-image-dev.yml`](ghcr-image-dev.md) is a separate workflow. It also runs on `main`, publishes `:dev` and `:dev-<sha>`, and does **not** deploy. The Container App must run the bare SHA from this workflow, not `:dev`.

## What the application actually exposes

Checked in this repository, not assumed:

| Fact | Where |
|---|---|
| Java **25** (`<java.version>25</java.version>`) | `pom.xml`. The test job reads that value and fails if `Dockerfile` is not `eclipse-temurin:<that>-jdk`. |
| Maven **3.10.0** | `.mvn/wrapper/maven-wrapper.properties`. The test job runs `./mvnw verify`. |
| Listen port **8080** | `Dockerfile` `EXPOSE 8080`. `SERVER_PORT` defaults to 8080. |
| `GET /actuator/health/readiness` | `management.endpoint.health.probes.enabled: true` and the `readiness` group (`readinessState`, `db`) in `src/main/resources/application.yaml`. Public: `SecurityConfig` permits `/actuator/health/**`. |
| `GET /actuator/health/liveness` | same probes switch; the `liveness` group does not include the database. |
| Answer body | with `management.endpoint.health.show-details: never` (`application.yaml`), so a healthy answer is `{"status":"UP"}` and nothing else. |
| Actuator port | health is on **8080** unless `MANAGEMENT_SERVER_PORT` is set. Setting that variable moves the actuator off the ingress port; the workflow's HTTP check would then see 404. Do not set it on this DEV app. |

Readiness is DOWN when the database is unreachable. Liveness stays UP, so a database outage must not restart the process.

## 1. Azure setup (once, by a person who can assign roles)

The workflow refuses to continue when `ca-ana-depot-api-dev` is missing, or when that app has no `ghcr.io` registry entry whose `passwordSecretRef` names an existing secret. It never calls `az group create`, `az containerapp create`, `az containerapp up` or `az acr`.

```bash
RG=rg-ana-depot-dev
APP=ca-ana-depot-api-dev
LOCATION=eastus
ENV_NAME=cae-ana-depot-dev          # any Consumption environment already in this group is fine; this name is only a suggestion
REPO=jodfedlet/ana-depot-api
```

### 1.1 Resource group, environment and Container App

Skip any command whose resource already exists. These commands are run by a person, not by GitHub Actions.

```bash
az group create -n "$RG" -l "$LOCATION"
az containerapp env create -n "$ENV_NAME" -g "$RG" -l "$LOCATION"
```

`az containerapp env create` without a workload profile creates a **Consumption** environment.

The app has to exist before the first successful deploy. The first image can come from [`publish-image-dev.yml`](ghcr-image-dev.md), which does not need Azure: after that workflow has pushed, create the app with the immutable tag it printed (`dev-<sha>`). The next run of **this** workflow replaces that image with the bare commit SHA.

```bash
read -rs GHCR_PULL_TOKEN
az containerapp create \
  -n "$APP" -g "$RG" --environment "$ENV_NAME" \
  --image "ghcr.io/jodfedlet/ana-depot-api:dev-<sha-from-publish-image-dev>" \
  --registry-server ghcr.io --registry-username "<github-user>" --registry-password "$GHCR_PULL_TOKEN" \
  --target-port 8080 --ingress external \
  --cpu 0.5 --memory 1.0Gi \
  --min-replicas 1 --max-replicas 1 \
  --revision-mode single
unset GHCR_PULL_TOKEN
```

`--registry-password` stores the token as a Container App secret and sets `passwordSecretRef`. It does not leave the token in the app's environment variables. Do not put the token in shell history, a file in this repository, or a GitHub secret. Confirm afterwards (the output must show a secret **name**, never the token):

```bash
az containerapp show -n "$APP" -g "$RG" \
  --query "properties.configuration.registries[?server=='ghcr.io'].{username:username,passwordSecretRef:passwordSecretRef}"
```

### 1.2 Identity for GitHub Actions (OIDC)

A user-assigned managed identity with one federated credential. No client secret is created. A service principal with the same subject and the same role works the same way.

```bash
az identity create -g "$RG" -n id-ana-depot-api-dev-github -l "$LOCATION"
GH_CLIENT_ID=$(az identity show -g "$RG" -n id-ana-depot-api-dev-github --query clientId -o tsv)
GH_PRINCIPAL_ID=$(az identity show -g "$RG" -n id-ana-depot-api-dev-github --query principalId -o tsv)

az identity federated-credential create -g "$RG" --identity-name id-ana-depot-api-dev-github \
  --name github-main \
  --issuer https://token.actions.githubusercontent.com \
  --subject "repo:${REPO}:ref:refs/heads/main" \
  --audiences api://AzureADTokenExchange
```

| Federated credential field | Value |
|---|---|
| Issuer | `https://token.actions.githubusercontent.com` |
| Subject | `repo:jodfedlet/ana-depot-api:ref:refs/heads/main` |
| Audience | `api://AzureADTokenExchange` |

Adding a GitHub environment to the deploy job would change the subject to `repo:jodfedlet/ana-depot-api:environment:<name>`. Do not add one unless you also change this credential. `workflow_dispatch` of `main` uses the same `ref:refs/heads/main` subject.

### 1.3 One role, on this Container App only

```bash
APP_ID=$(az containerapp show -n "$APP" -g "$RG" --query id -o tsv)
az role assignment create \
  --assignee-object-id "$GH_PRINCIPAL_ID" \
  --assignee-principal-type ServicePrincipal \
  --role "Container Apps Contributor" \
  --scope "$APP_ID"
```

There is no `AcrPush` and no `AcrPull` assignment. The identity is not granted anything on the resource group or the subscription, so it cannot create another app, a registry, or a resource group. `Container Apps Contributor` on this one app is enough to update the image and to list revision and secret **names**. It can also change that app's configuration; the workflow never does. There is no built-in role that means only "set the image".

Role assignments can take a few minutes to appear. The workflow does not call `az containerapp secret show`, which would print secret values.

### 1.4 GHCR pull credential (the only long-lived registry secret)

`GITHUB_TOKEN` dies when the workflow job ends, so the Container App cannot use it to pull. For a **private** package, Azure pulls with a username and a password stored as a Container App secret.

Create the credential once, on the account that owns the package or on a dedicated machine user that has been granted read access to it:

* Scope is **`read:packages` only**. No `write:packages`, no `repo`, no `delete:packages`.
* A classic personal access token is the form that can read GHCR packages. Check GitHub's current token documentation before creating one: fine-grained tokens may still be unable to read container packages.
* Give it an expiry and put the renewal on the team calendar. An expired token makes the **next** revision fail to pull. The revision that is already running keeps its image.
* Store it only in the Container App. Do not commit it, do not add it as a GitHub Actions secret, and do not print it. The workflow never receives it.

If section 1.1 already set the registry, this is done. To rotate the token, or to attach it when the registry entry is missing:

```bash
read -rs GHCR_PULL_TOKEN
az containerapp secret set -n "$APP" -g "$RG" --secrets "ghcr-pull-token=${GHCR_PULL_TOKEN}"
unset GHCR_PULL_TOKEN

az containerapp registry set -n "$APP" -g "$RG" \
  --server ghcr.io \
  --username "<github-user>" \
  --password-secret-ref ghcr-pull-token
```

`secret set` and `registry set` are operator commands. Passing the token on the command line can show it briefly in the process list; prefer a local shell, never CI, and never `--debug` (debug traces arguments).

The workflow then checks three things and stops if any is missing: a `ghcr.io` registry entry, a non-empty `username`, and a `passwordSecretRef` whose name is present in `az containerapp secret list`. It prints the username and the secret **name**. It does not print the secret value.

### 1.5 Configuration the workflow does not change

* **Ingress** external, target port **8080**. The workflow calls `https://<revision-host>/actuator/health/readiness`. If ingress is internal, that call is skipped and the revision must already be `Healthy` (probes below). Otherwise the run fails.
* **Revision mode Single** (recommended). A new revision then takes traffic when it is ready, and the previous revision is deactivated. In **Multiple** mode the workflow still updates the image and checks the new revision's own hostname, but it does not move traffic; you do that yourself (rollback, below).
* **Probes**, on port 8080 (Portal, or the container's YAML). Startup uses liveness so a slow JVM is not killed for a database that is not up yet; the measured cold start on a small CPU was 61–102 s, so the startup window is 180 s:

  ```yaml
  probes:
    - type: Startup
      httpGet: { path: /actuator/health/liveness, port: 8080 }
      periodSeconds: 10
      failureThreshold: 18
    - type: Liveness
      httpGet: { path: /actuator/health/liveness, port: 8080 }
      periodSeconds: 10
      failureThreshold: 3
    - type: Readiness
      httpGet: { path: /actuator/health/readiness, port: 8080 }
      periodSeconds: 10
      failureThreshold: 3
  ```

  Without probes, Azure reports health `None`. The workflow still accepts `Running` + `None` and then requires the HTTP readiness check.
* **Application configuration** comes from Container App secrets and environment variables ([`api.dev.env.template`](api.dev.env.template)): `SPRING_PROFILES_ACTIVE=dev` (set by the deploy workflow), `SPRING_DATASOURCE_USERNAME` / `_PASSWORD` for the Supabase DEV database, Supabase URL / JWT issuer, and the other DEV values. Never from this repository and never from the workflow. The image has no `.env` and runs as uid 10001; the workflow fails the build if that is not true.
* **No second deployment path.** `az containerapp github-action show -n "$APP" -g "$RG"` must say there is none. Do not use `az containerapp up`, `az containerapp github-action add`, or the portal's Continuous deployment. Those generate their own workflow and credentials.

## 2. GitHub setup (repository `jodfedlet/ana-depot-api`)

**Actions permissions.** Settings → Actions → General → Workflow permissions must allow the job to request `packages: write` and `id-token: write`. "Read and write permissions" does. A repository or organization policy that caps `GITHUB_TOKEN` at read makes the push fail with `denied` / `permission_denied`. The workflow still asks only for what each job needs: the test job gets `contents: read`; the deploy job gets `contents: read`, `packages: write` and `id-token: write`.

**Secrets** (Settings → Secrets and variables → Actions → Repository secrets). These three are identifiers. They are stored as secrets so the logs mask them. They are not passwords.

| Secret | Value |
|---|---|
| `AZURE_CLIENT_ID` | client ID of the managed identity in section 1.2 |
| `AZURE_TENANT_ID` | `az account show --query tenantId -o tsv` |
| `AZURE_SUBSCRIPTION_ID` | `az account show --query id -o tsv` (the subscription that contains `rg-ana-depot-dev`) |

Do not create `AZURE_CLIENT_SECRET`, an ACR password, a publish profile, or the GHCR pull token here.

**Variables.** The workflow does not read repository variables. Resource names are fixed in the workflow file. Delete leftovers from the old ACR workflow if they exist, so nobody thinks they are still used:

* `AZURE_RESOURCE_GROUP` (old default `ana-company-dev-rg` was wrong)
* `AZURE_CONTAINER_APP` (old default `ana-depot-api-dev` was wrong)
* `ACR_NAME`
* `ACR_LOGIN_SERVER`

**Package.** After the first successful push: GitHub → Packages → `ana-depot-api` → Package settings. Visibility stays **Private**. Under Manage Actions access, this repository has **Write** (the image label `org.opencontainers.image.source` links it; add the link if it is missing, or the next push is denied).

Protect `main` (pull request and passing checks). Every push to `main` deploys to DEV.

## 3. First deployment

1. Sections 1 and 2 are done. `az containerapp show -n ca-ana-depot-api-dev -g rg-ana-depot-dev --query "{location:location,image:properties.template.containers[0].image}"` shows `eastus` and an image the app was created with.
2. The registry query in section 1.1 shows a `ghcr.io` username and a `passwordSecretRef`.
3. DEV environment variables and secrets are set on the app (`SPRING_PROFILES_ACTIVE=dev` and the Supabase DEV database). Probes from section 1.5 are set.
4. Run the workflow on `main` (push, or *Run workflow* on `main`). The test job must be green. The deploy job then pushes `ghcr.io/jodfedlet/ana-depot-api:<full-sha>` and points the app at that tag.
5. A run that starts before the app exists fails in **Confirm the Container App exists** and does not create anything. Create the app (section 1.1), then re-run the workflow. Re-running rebuilds and re-tests that same commit.

## 4. Triggering a deployment

* **Automatic:** push or merge to `main`.
* **Manual:** Actions → "Deploy API (dev)" → *Run workflow* → branch `main`. Or `gh workflow run deploy-dev.yml --ref main`.
* **Re-deploy an older commit:** open that commit's run and *Re-run all jobs* (it rebuilds and re-tests that SHA), or roll back without a rebuild (section 6).

## 5. Inspecting the result

**GitHub.** Job `test` is Maven. Job `deploy` confirms the app, builds, pushes, updates, then *Verify the new revision*. That step prints running state and health every 10 seconds (up to 10 minutes), then the readiness answer (up to 3 minutes). The run fails when the revision is `Failed` or `Degraded`, when it is not `Running` in time, or when readiness is not HTTP 200 with `"status":"UP"`. The summary lists the commit, the image, the app and the revision name.

A failed GitHub run does **not** by itself change Azure back. In Single revision mode the new revision may already be the active one. Use section 6 if it should not be serving.

**Azure.**

```bash
az containerapp revision list -n ca-ana-depot-api-dev -g rg-ana-depot-dev -o table
az containerapp show -n ca-ana-depot-api-dev -g rg-ana-depot-dev \
  --query "properties.template.containers[0].image" -o tsv
az containerapp logs show -n ca-ana-depot-api-dev -g rg-ana-depot-dev --follow
```

The active image tag is the commit SHA. Portal: Container Apps → `ca-ana-depot-api-dev` → Revisions and replicas, Log stream, Containers.

`az containerapp logs` is where a `prod` startup failure names the missing variable (`Production configuration is incomplete: …`). An `ImagePullBackOff` / `unauthorized` on the new revision means the pull token expired, lacks `read:packages`, or the username cannot see the private package. Rotate it with section 1.4. The running revision is unaffected until the next pull.

## 6. Rolling back

Every deployed image stays in GHCR under its commit SHA. A rollback runs a previous SHA. It does not rebuild.

1. Find the previous good image from `az containerapp revision list -n ca-ana-depot-api-dev -g rg-ana-depot-dev -o table`, or from the previous green run's summary. The image looks like `ghcr.io/jodfedlet/ana-depot-api:<old-sha>`.
2. **Single** revision mode: deploy that image as a new revision.

   ```bash
   az containerapp update -n ca-ana-depot-api-dev -g rg-ana-depot-dev \
     --image ghcr.io/jodfedlet/ana-depot-api:<old-sha>
   ```

   Or: Portal → Revisions and replicas → the previous revision → Activate, then deactivate the bad one.

   **Multiple** revision mode: move traffic, without assuming the new revision already has it.

   ```bash
   az containerapp ingress traffic set -n ca-ana-depot-api-dev -g rg-ana-depot-dev \
     --revision-weight <good-revision>=100
   ```

3. Confirm the revision and the application:

   ```bash
   az containerapp show -n ca-ana-depot-api-dev -g rg-ana-depot-dev \
     --query "properties.template.containers[0].image" -o tsv
   curl --fail-with-body --max-time 15 \
     "https://<revision-or-app-host>/actuator/health/readiness"
   ```

   Expect HTTP 200 and `{"status":"UP"}`.
4. Fix forward on `main` before the next push. A push to `main` deploys again. Revert or fix the commit first, or disable the workflow (Actions → Deploy API (dev) → … → Disable workflow) until you mean to deploy.

**Database.** Flyway runs at startup and does not roll back. An older image then runs against the schema the newer one already migrated. That is safe for additive migrations. Before rolling back past a migration that drops or renames a column, read `src/main/resources/db/migration`: `ddl-auto=validate` will refuse to start if the entities and the schema disagree. Do not edit a migration that has already run.

## 7. Verification status of this workflow file

Checked on a developer machine while writing this version. **Not checked:** no workflow run on GitHub, no push to GHCR, no `az` call, no change to Azure. The OIDC exchange, the role, and the first pull succeed or fail only on the first real run.

| Check | Result |
|---|---|
| `pom.xml` `java.version` | `25`. The test job's extractor prints `25`, and `Dockerfile` uses `eclipse-temurin:25-jdk` / `25-jre`. |
| Readiness route | present, public, status-only under the `prod` profile (section "What the application actually exposes") |
| Workflow syntax | `actionlint` 1.7.7 with ShellCheck 0.10.0: no findings. `bash -n` on all 12 `run` scripts: pass. |
| `./mvnw verify` (Java 25.0.1, Maven 3.10.0) | **Failed on this working tree** (731 tests, 18 failures, 55 errors, 7 skipped). The failures are in the uncommitted application work (email copy, manual payments, Flyway, a hardcoded Supabase host in `application.yaml`), not in this workflow. A red test job blocks deployment, which is what the workflow is for. |
| Live deploy | not run, on purpose |
