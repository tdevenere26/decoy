# Orchestratore delle catene. Si costruisce dalla radice del repository (serve il pom.xml padre):
#   docker compose build orchestrator

# --- 1) compilazione ---
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# la cache di Maven sopravvive tra una build e l'altra (non si riscarica tutto ogni volta).
# La cache di Maven è condivisa tra le build dei tre moduli Java (proxy, pannello, orchestratore)
# e Compose li costruisce in parallelo. "sharing=locked": una build alla volta la usa. Senza, una
# build poteva trovare la cartella di Maven copiata a metà dal wrapper di un'altra (la copia da
# /tmp alla cache non è istantanea: sono file system diversi) e fallire con "exit code: 127"
# (bin/mvn non ancora presente): è successo nella CI su main il 22/12/2026.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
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
