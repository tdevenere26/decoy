# Orchestratore delle catene. Si costruisce dalla radice del repository (serve il pom.xml padre):
#   docker compose build orchestrator

# --- 1) compilazione ---
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# la cache di Maven sopravvive tra una build e l'altra (non si riscarica tutto ogni volta)
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -q -B -pl orchestrator -am package -DskipTests

# --- 2) immagine finale: solo il runtime Java, senza compilatore né sorgenti ---
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10003 --home-dir /nonexistent --shell /usr/sbin/nologin orchestrator \
 && mkdir -p /app
COPY --from=build /src/orchestrator/target/orchestrator.jar /app/
COPY --from=build /src/orchestrator/target/lib /app/lib
# Le catene fanno parte dell'immagine: il container non monta cartelle del computer (RS7).
# Una catena nuova è solo un file YAML (RNF7): basta ricostruire l'immagine.
COPY scenarios/ /scenarios/
USER orchestrator
ENTRYPOINT ["java", "-jar", "/app/orchestrator.jar"]
