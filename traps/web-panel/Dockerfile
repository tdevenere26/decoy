# Pannello web esca. Si costruisce dalla radice del repository:  docker compose build web-panel

# --- 1) compilazione (i test d'integrazione richiedono Docker: qui si saltano, girano con ./mvnw verify)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -q -B -pl traps/web-panel -am package -DskipTests

# --- 2) immagine finale: solo JRE, utente non root, documenti finti
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10002 --home-dir /nonexistent --shell /usr/sbin/nologin webpanel \
 && mkdir -p /app /srv/documenti /var/log/decoy/web \
 && chown webpanel:webpanel /srv/documenti /var/log/decoy/web
COPY --from=build /src/traps/web-panel/target/web-panel.jar /app/web-panel.jar
COPY traps/web-panel/documenti/ /srv/documenti/
USER webpanel
EXPOSE 80
# -XX:-UsePerfData: niente /tmp/hsperfdata_*, che il path traversal leggerebbe (riga di comando
# della JVM: rivelerebbe com'è fatta l'esca)
ENTRYPOINT ["java", "-XX:-UsePerfData", "-jar", "/app/web-panel.jar"]
