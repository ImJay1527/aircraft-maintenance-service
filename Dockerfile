# ---- build stage ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline -B || true
COPY src ./src
RUN mvn -B clean package -DskipTests

# ---- run stage (non-root) ----
FROM eclipse-temurin:21-jre
LABEL org.opencontainers.image.source="https://github.com/ImJay1527/aircraft-maintenance-service"
LABEL org.opencontainers.image.description="AISafe Aircraft & Maintenance Microservice (LETI-SIDIS Group 8)"
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 1001 appgroup \
    && useradd --system --uid 1001 --gid appgroup --no-create-home --shell /usr/sbin/nologin appuser

WORKDIR /app
COPY --from=build --chown=appuser:appgroup /app/target/aircraft-maintenance-service-*.jar app.jar

USER 1001:1001
EXPOSE 8081

ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Djava.security.egd=file:/dev/./urandom -jar app.jar"]
