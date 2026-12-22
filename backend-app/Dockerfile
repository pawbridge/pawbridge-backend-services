# PawBridge modular monolith runtime image (production). Built locally on the Mac mini and not pushed to a registry.
# Build from a main commit after `./gradlew :boot:bootJar` (see README "운영 배포"):
#   docker build --pull=false --build-arg GIT_SHA=$(git rev-parse HEAD) -t pawbridge-monolith:prod-<sha12> backend-app
# eclipse-temurin:21-jre-noble, pinned by digest (JAVA_VERSION=jdk-21.0.13.1+2 at pull time).
FROM eclipse-temurin:21-jre-noble@sha256:24993b031606539deb2743c4623a63285995177fcabbf8f99378a241dddab5f7

ARG GIT_SHA=unknown
LABEL org.opencontainers.image.title="pawbridge-monolith" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.description="PawBridge modular monolith (production)"

RUN groupadd --system --gid 10001 pawbridge \
 && useradd --system --uid 10001 --gid pawbridge --home-dir /app --shell /usr/sbin/nologin pawbridge \
 && mkdir -p /app /tmp/pawbridge \
 && chown -R pawbridge:pawbridge /app /tmp/pawbridge

# Drop emSign Root CA - G1 (eMudhra) from the JDK trust store. Mozilla and Chrome distrust its TLS certificates
# issued after 2026-11-16 because of eMudhra's weak-key intermediates; Java has no date-limited distrust, so it
# would still trust them. None of the monolith's outbound hosts chain to this root.
RUN keytool -delete -cacerts -storepass changeit \
      -alias "cn_emsign_root_ca__g1,o_emudhra_technologies_limited,ou_emsign_pki,c_in [jdk]"

WORKDIR /app
COPY --chown=pawbridge:pawbridge boot/build/libs/pawbridge-backend-app.jar /app/app.jar

USER 10001:10001
# application.properties binds 127.0.0.1 by default; containers must listen on all interfaces.
# TZ makes the JVM default zone, the logs and Spring Batch's own records Korean time. It is separate from
# JAVA_TOOL_OPTIONS because a deployment may replace that variable as a whole.
ENV TZ=Asia/Seoul \
    SERVER_ADDRESS=0.0.0.0 \
    PAWBRIDGE_MANAGEMENT_ADDRESS=0.0.0.0 \
    PAWBRIDGE_MANAGEMENT_PORT=9464 \
    PAWBRIDGE_SERVER_PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError -Djava.io.tmpdir=/tmp/pawbridge"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
