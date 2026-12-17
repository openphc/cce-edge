# ==============================================================================
# hmis-stub
# ==============================================================================
# A runtime image around the boot jar, which the Gradle build makes first:
#
#     ./gradlew bootJar
#     docker build -t hmis-stub .
#
# The image holds no configuration of its own: each facility's stub is configured from the
# environment (README.md).
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine

# wget: the health check below.
RUN apk add --no-cache wget

RUN addgroup -g 1001 stub && adduser -u 1001 -G stub -s /bin/sh -D stub

WORKDIR /app

COPY --chown=stub:stub build/libs/hmis-stub.jar app.jar

USER stub

# The stub's API, and where its ONIX routes Beckn messages and flags.
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["/usr/bin/wget", "--no-verbose", "--tries=1", "--spider", "http://127.0.0.1:8080/actuator/health"]

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar \"$@\"", "--"]
