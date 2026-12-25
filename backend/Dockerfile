# syntax=docker/dockerfile:1
# RidePool API: Spring Boot on Java 21.
#
# The jar is built once on the CI machine's own architecture ($BUILDPLATFORM): bytecode runs anywhere,
# so the arm64 image (Oracle Cloud Ampere) needs no emulated Maven build. Only the JRE stage is per-arch.

FROM --platform=$BUILDPLATFORM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -q -B dependency:go-offline
COPY src ./src
# Tests run in the CI test job against real Postgres/Redis containers, not inside the image build.
RUN --mount=type=cache,target=/root/.m2 mvn -q -B -DskipTests package \
 && java -Djarmode=tools -jar target/ridepool-backend-*.jar extract --layers --launcher --destination /extracted

FROM eclipse-temurin:21-jre-noble AS runtime
WORKDIR /app
RUN groupadd --system app && useradd --system --gid app --no-create-home app \
 && apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
# Layers from least to most often changed, so a code-only change re-pushes only the last one.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
ENV SPRING_PROFILES_ACTIVE=prod \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080 8081
HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=4 \
  CMD curl -fsS http://127.0.0.1:8081/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
