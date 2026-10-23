# ╔══════════════════════════════════════════════════════════════╗
# ║  AIOS — Cloud Native Dockerfile (Multi-stage Build)        ║
# ║  Universal AI Operating System                              ║
# ╚══════════════════════════════════════════════════════════════╝

# ── Stage 1: Builder ──────────────────────────────────────────
FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /build

# Copy pom.xml first for dependency caching
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source and build
COPY src ./src
RUN mvn clean package -DskipTests -B

# ── Stage 2: Runtime ─────────────────────────────────────────
FROM eclipse-temurin:21-jre-jammy

LABEL maintainer="AIOS Team"
LABEL description="AIOS — Universal AI Operating System Kernel"
LABEL version="0.1.0"

# The healthcheck is part of the release contract; the JRE image does not
# ship curl, so install only the small runtime probe and certificates.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --create-home --home-dir /opt/aios --shell /usr/sbin/nologin aios

# Create app directory
WORKDIR /opt/aios

# Copy fat jar from builder
COPY --from=builder /build/target/aios.jar /opt/aios/aios-java.jar

# Copy web dashboard resources
COPY --from=builder /build/src/main/resources/web /opt/aios/web

# Expose Javalin Dashboard & Gateway port
EXPOSE 8080

# Safe container defaults.  A non-loopback container bind is permitted only
# with the team/token profile; the secret and formal identity must be supplied
# by the operator/secret manager and are never baked into this image.
ENV AIOS_PROFILE=team
ENV AIOS_BIND_ADDRESS=0.0.0.0
ENV AIOS_AUTH_MODE=token
ENV AIOS_PORT=8080
ENV AIOS_DATA_ROOT=/opt/aios/data
ENV JAVA_OPTS=""

RUN mkdir -p /opt/aios/data \
    && chown -R aios:aios /opt/aios
USER aios

# Health check
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
    CMD curl -f http://localhost:8080/ || exit 1

# Launch AIOS Kernel
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar /opt/aios/aios-java.jar --profile=${AIOS_PROFILE} --auth-mode=${AIOS_AUTH_MODE} --port=${AIOS_PORT} --bind-address=${AIOS_BIND_ADDRESS} --data-root=${AIOS_DATA_ROOT}"]
