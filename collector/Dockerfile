# Collettore degli eventi. Si costruisce dalla radice del repository:  docker compose build collector

# --- 1) compilazione (i test d'integrazione richiedono Docker: qui si saltano, girano con ./mvnw verify)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# Cache di Maven condivisa con le altre build Java, una build alla volta (vedi web-panel/Dockerfile).
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -q -B -pl collector -am package -DskipTests

# --- 2) immagine finale: solo JRE, utente non root. Nessun token nell'immagine: arrivano all'avvio.
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10004 --home-dir /nonexistent --shell /usr/sbin/nologin collector \
 && mkdir -p /app /anchors \
 && chown collector:collector /anchors
COPY --from=build /src/collector/target/collector.jar /app/collector.jar
USER collector
EXPOSE 8080
ENTRYPOINT ["java", "-XX:-UsePerfData", "-jar", "/app/collector.jar"]
