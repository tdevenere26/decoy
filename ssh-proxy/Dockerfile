# Proxy SSH. Si costruisce dalla radice del repository (serve il pom.xml padre e tutti i moduli
# che elenca, anche quelli delle compagne):  docker compose build ssh-proxy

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
    ./mvnw -q -B -pl ssh-proxy -am package -DskipTests

# --- 2) immagine finale: solo il runtime Java, senza compilatore né sorgenti ---
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --home-dir /nonexistent --shell /usr/sbin/nologin sshproxy \
 && mkdir -p /app /recordings /var/lib/ssh-proxy /var/log/decoy/ssh \
 && chown sshproxy:sshproxy /recordings /var/lib/ssh-proxy /var/log/decoy/ssh
COPY --from=build /src/ssh-proxy/target/ssh-proxy.jar /app/
COPY --from=build /src/ssh-proxy/target/lib /app/lib
USER sshproxy
# porta 22 senza essere root: Docker permette le porte basse nei container
# (net.ipv4.ip_unprivileged_port_start=0)
EXPOSE 22
ENTRYPOINT ["java", "-jar", "/app/ssh-proxy.jar"]
