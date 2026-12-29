# Ana Dépôt API — container image (Spring Boot 4.1 / Java 25 / Maven 3.10 via the project's own wrapper).
#
#   docker build -t ana-depot-api:local .
#
# Stateless by design: nothing is written to the container filesystem (uploads go to object storage, state to PostgreSQL), so any platform that
# replaces or restarts the container at will is fine. NO configuration and NO secret is baked into the image: every value (database, token
# verification, storage, e-mail, ...) arrives as an environment variable at run time (docs/deployment/ghcr-image-dev.md, docs/staging/api.staging.env.template).
# The image runs as a non-root user and shuts down gracefully on SIGTERM.
#
# The build stage does NOT run the test suite (it needs Docker-in-Docker for Testcontainers); CI runs `mvn verify` before the image is published.

# ---- build: the same JDK (25) the pom targets, and the Maven version the repository pins (.mvn/wrapper/maven-wrapper.properties) ----
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY mvnw ./
COPY .mvn .mvn
COPY pom.xml ./
# Resolve dependencies in their own layer so a source-only change does not download them again.
RUN ./mvnw -B -q -DskipTests dependency:go-offline
COPY src ./src
RUN ./mvnw -B -q -DskipTests package \
 && mv target/ana-depot-api-*.jar target/app.jar \
 && java -Djarmode=tools -jar target/app.jar extract --layers --destination /workspace/layers

# ---- run ----
FROM eclipse-temurin:25-jre
# Set by CI so the registry shows which commit and repository an image came from (and links the package to the repository).
ARG IMAGE_SOURCE=""
ARG IMAGE_REVISION=""
LABEL org.opencontainers.image.title="ana-depot-api" \
      org.opencontainers.image.description="Ana Dépôt backend API" \
      org.opencontainers.image.source="${IMAGE_SOURCE}" \
      org.opencontainers.image.revision="${IMAGE_REVISION}"
RUN groupadd --system --gid 10001 ana && useradd --system --uid 10001 --gid ana --no-create-home --shell /usr/sbin/nologin ana
WORKDIR /app
COPY --from=build /workspace/layers/dependencies/ ./
COPY --from=build /workspace/layers/spring-boot-loader/ ./
COPY --from=build /workspace/layers/snapshot-dependencies/ ./
COPY --from=build /workspace/layers/application/ ./
# Numeric user: a platform that refuses to run images as root can verify it without reading /etc/passwd.
USER 10001:10001
EXPOSE 8080
# Heap = 75 % of the container's memory limit (the rest is metaspace, thread stacks, direct buffers); exit on OOM so the platform restarts a clean process.
# The release Sentry and New Relic report.
ENV APP_RELEASE="${IMAGE_REVISION}"
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"
# Graceful shutdown (server.shutdown=graceful, application.yaml): on SIGTERM the server stops taking new requests and finishes the ones in flight for up to
# SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE (30s by default). `exec` form: the JVM is PID 1 and receives the signal itself.
# Probes (the platform's, not Docker's): liveness GET /actuator/health/liveness, readiness GET /actuator/health/readiness, both public and without details.
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
