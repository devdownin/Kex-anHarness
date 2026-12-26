# syntax=docker/dockerfile:1

FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
# Le wrapper Maven plutôt qu'une image maven:*-temurin-21 : la version de Maven est celle
# du dépôt, et la construction ne dépend pas de l'existence d'un tag amont.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY src/ src/
# Cache BuildKit du dépôt local : une reconstruction après modification du code ne
# retélécharge pas les dépendances, sans étape dependency:go-offline distincte.
#
# La boucle d'abord : le `wget` de `mvnw` ne réessaie pas, et .mvn/maven.config ne vaut qu'une fois
# Maven lancé. Un refus passager de repo.maven.apache.org faisait échouer l'image en 0,2 s.
RUN --mount=type=cache,target=/root/.m2 \
    for attempt in 1 2 3 4; do ./mvnw -q -v > /dev/null && break; sleep $((attempt * 15)); done; \
    ./mvnw -B --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/*.jar /app/app.jar
# Pas de HEALTHCHECK ici : l'image n'embarque ni curl ni wget, et les installer pour sonder
# /actuator/health coûterait une couche apt. La sonde est dans docker-compose.yml.
#
# `pebble` (le superviseur de service de l'image Ubuntu de base, pas notre code) n'est jamais
# invoqué — l'ENTRYPOINT lance `java` directement, en PID 1. Retiré plutôt que laissé mort :
# `publish.yml` scanne l'image avant de la publier, et un binaire qu'on ne peut ni corriger (il
# n'est pas dans notre arbre de dépendances) ni justifier de garder bloquerait chaque publication
# jusqu'à ce qu'une image de base amont le corrige. `-f` : ne pas faire échouer la construction si
# une future image de base ne le porte plus.
#
# Même raisonnement pour `curl` et `libcurl4t64`, que l'image de base installe et que rien ici
# n'appelle — les sondes passent par `/dev/tcp`. Seul `curl` dépend de `libcurl4t64`. Une CVE
# HIGH sur ce `curl` a bloqué le scan sans qu'aucune ligne de notre code ne soit en cause.
# `dpkg --purge` ne fait qu'avertir pour un paquet déjà absent.
#
# La glibc, elle, ne se retire pas : quand le scan la trouve vulnérable avec un correctif publié
# (CVE-2026-136270, `libc-bin` 2.43-2ubuntu2.8), on met à niveau ses seuls paquets plutôt
# qu'attendre une image amont reconstruite. `--only-upgrade` n'installe rien de nouveau, et la
# liste apt part dans la même couche.
# `passwd` et `login.defs` (shadow-utils) suivent la même règle depuis CVE-2026-150246 : ce sont des
# paquets essentiels du système, qui ne se purgent pas sans casser `dpkg`.
RUN rm -f /usr/bin/pebble \
    && dpkg --purge curl libcurl4t64 \
    && apt-get update \
    && apt-get install -y --no-install-recommends --only-upgrade \
        libc-bin libc6 libc-gconv-modules-extra locales passwd login.defs \
    && rm -rf /var/lib/apt/lists/*

# Tout ce que l'agent retient hors base : souvenirs long terme, compétences approuvées, charte,
# et les connexions MCP chiffrées créées dans la console. Le chemin est posé explicitement plutôt
# que laissé à `user.home` : l'uid 10001 n'a pas d'entrée dans /etc/passwd, `getpwuid` n'a donc
# rien à rendre, et la valeur de repli varie selon la JVM. Un chemin absolu ne dépend d'aucune de
# ces deux choses.
#
# VOLUME pour que ces fichiers n'atterrissent jamais dans la couche d'écriture du conteneur, qui
# part avec lui : sans lui, une compétence approuvée par un humain disparaissait au premier
# `docker compose up --force-recreate`. Un volume nommé reste préférable, et docker-compose.yml
# en monte un — celui-ci n'est que le filet.
ENV KEX_AGENT_MEMORY_STORAGE_DIRECTORY=/var/lib/kex/memory \
    KEX_MCP_RUNTIME_STORAGE_PATH=/var/lib/kex/mcp-servers.enc \
    KEX_AGENT_SUPERVISION_PROCESS_STORE_PATH=/var/lib/kex/processes.json \
    KEX_AGENT_FORECASTS_STORE_PATH=/var/lib/kex/forecast-associations.json \
    KEX_AGENT_TASKS_STORE_PATH=/var/lib/kex/tasks \
    KEX_AGENT_TOKEN_BUDGET_STORE_PATH=/var/lib/kex/budgets.json \
    KEX_AGENT_HARNESS_RESULTS_STORE_PATH=/var/lib/kex/tool-results.json \
    KEX_A2A_CLIENT_STORAGE_PATH=/var/lib/kex/a2a-agents.enc \
    KEX_A2A_CLIENT_DELEGATIONS_PATH=/var/lib/kex/a2a-delegations.json \
    KEX_AGENT_WORKSPACE_STORAGE_DIRECTORY=/var/lib/kex/workspace \
    KEX_AGENT_INVESTIGATION_STORE_PATH=/var/lib/kex/investigations \
    KEX_AGENT_INVESTIGATION_MEMORY_STORE_PATH=/var/lib/kex/incidents \
    KEX_AGENT_ARGOS_PROPOSALS_STORE_PATH=/var/lib/kex/argos-proposals
# `chown` et pas `install -o` : `install` résout son propriétaire par `getpwnam`, et le refuse
# quand il est numérique et absent de /etc/passwd — soit exactement la situation que le paragraphe
# ci-dessus décrit. `chown` accepte un uid numérique sans entrée correspondante. Le coreutils de
# certaines machines de développement l'accepte, celui de l'image de base non : l'erreur
# n'apparaît donc qu'à la construction de l'image.
RUN mkdir -p /var/lib/kex/memory \
    && chmod 700 /var/lib/kex /var/lib/kex/memory \
    && chown -R 10001:10001 /var/lib/kex
VOLUME /var/lib/kex

EXPOSE 8081
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
