# Market Maker bot. Multi-stage: Maven build -> JRE 21 runtime.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /build/target/market-maker-*.jar app.jar
USER app
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
HEALTHCHECK --interval=15s --timeout=3s --start-period=15s --retries=3 \
  CMD sh -c "tr '\\0' ' ' < /proc/1/cmdline | grep -q app.jar || exit 1"
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
