# syntax=docker/dockerfile:1
# OrgAsk's image. It's built inside Docker, so the machine needs neither Java nor Gradle (ADR-0026).

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.gradle ./gradlew :app:bootJar --no-daemon --console=plain -q \
    && java -Djarmode=tools -jar app/build/libs/app.jar extract --layers --destination /layers

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home orgask
WORKDIR /app
# One layer each, the ones that change least first: an update usually replaces only the last.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER orgask
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
