# ==============================================================================
# cce-edge
# ==============================================================================
# A runtime image around the boot jar, which the Gradle build makes first. The build needs the
# submodules under libs/, so it runs where they are checked out rather than inside Docker:
#
#     ./gradlew bootJar
#     docker build -t cce-edge .
#
# The image holds no configuration of its own (N-7). The database comes from DB_HOST, DB_PORT, DB_NAME,
# DB_USERNAME and DB_PASSWORD; DB_PASSWORD has no default, and neither have CCE_EDGE_PARTICIPANT_ID,
# the served facility's subscriber id; CCE_EDGE_ONIX_CALLER_URL, the Sygnal caller module of the
# installation's ONIX; CCE_EDGE_NETWORK_ID, the network and its registry, as <namespace>/<registry>;
# and CCE_EDGE_REGISTRY_URL, the DeDi service. Every other key of application.yml can be set the same
# way.
# The edge needs no Kafka broker (R-7).
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine

# wget: the health check below.
RUN apk add --no-cache wget

RUN addgroup -g 1001 cce && adduser -u 1001 -G cce -s /bin/sh -D cce

WORKDIR /app

COPY --chown=cce:cce build/libs/cce-edge.jar app.jar

USER cce

# The application's default port. EXPOSE and the health check follow it, so change all three together.
ENV SERVER_PORT=8090

EXPOSE 8090

# The audit converter's OTLP gRPC listener, for the installation's ONIX only (CR-1). Follows
# CCE_EDGE_CONVERTER_OTLP_PORT.
EXPOSE 4317

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD ["/usr/bin/wget", "--no-verbose", "--tries=1", "--spider", "http://127.0.0.1:8090/actuator/health"]

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
