FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -q -B -pl api -am package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10005 --home-dir /nonexistent --shell /usr/sbin/nologin api \
 && mkdir -p /app
COPY --from=build /src/api/target/api.jar /app/api.jar
USER api
ENTRYPOINT ["java", "-XX:-UsePerfData", "-jar", "/app/api.jar"]
