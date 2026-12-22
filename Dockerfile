FROM eclipse-temurin:21-jdk AS builder

WORKDIR /build

COPY gradle ./gradle
COPY gradlew ./
COPY build.gradle.kts settings.gradle.kts ./
COPY AndroidCompat/build.gradle.kts ./AndroidCompat/
COPY AndroidCompat/Config/build.gradle.kts ./AndroidCompat/Config/

RUN ./gradlew dependencies --no-daemon || true

COPY src ./src
COPY AndroidCompat/src ./AndroidCompat/src
COPY AndroidCompat/Config/src ./AndroidCompat/Config/src

RUN ./gradlew installDist --no-daemon --stacktrace && \
    rm -rf /root/.gradle/caches/*/scripts* \
           /root/.gradle/caches/*/fileHashes \
           /root/.gradle/caches/*/javaCompile

FROM eclipse-temurin:21-jre-noble

RUN groupadd -r mihon && \
    useradd -r -g mihon -d /home/mihon -m mihon

ENV PLAYWRIGHT_BROWSERS_PATH=/opt/playwright-browsers
RUN apt-get update && \
    apt-get install -y --no-install-recommends curl procps tini nodejs npm && \
    mkdir -p /opt/playwright-browsers && \
    npx playwright@1.51.0 install --with-deps chromium && \
    chown -R mihon:mihon /opt/playwright-browsers && \
    apt-get remove -y nodejs npm && \
    apt-get autoremove -y && \
    rm -rf /var/lib/apt/lists/* /root/.npm
ENV PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1

WORKDIR /app

COPY --from=builder --chown=mihon:mihon /build/build/install/mihon_gateway/lib ./lib
COPY --from=builder --chown=mihon:mihon /build/build/install/mihon_gateway/bin ./bin
COPY healthcheck.sh ./

RUN mkdir -p /home/mihon/.local/share/mihon_gateway && \
    chown -R mihon:mihon /home/mihon

USER mihon

EXPOSE 50051

ENV DATA_DIR=/home/mihon/.local/share/mihon_gateway \
    GRPC_PORT=50051 \
    JAVA_OPTS="-Xmx512m -XX:+UseSerialGC"

VOLUME ["/home/mihon/.local/share/mihon_gateway"]

HEALTHCHECK --interval=30s --timeout=10s --start-period=60s CMD ["sh", "healthcheck.sh"]

ENTRYPOINT ["tini", "-s", "--"]
CMD ["./bin/mihon_gateway"]
