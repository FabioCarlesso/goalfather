# syntax=docker/dockerfile:1

# ─── Build stage ──────────────────────────────────────────────────────────
# Gradle 8.11.1 + JDK 21 (mesma versão do wrapper). Copiamos os arquivos de
# build ANTES do código-fonte para que a camada de dependências fique em cache
# e só seja refeita quando build.gradle.kts/settings mudarem.
FROM gradle:8.11.1-jdk21 AS build
WORKDIR /workspace

COPY build.gradle.kts settings.gradle.kts ./
COPY gradle ./gradle
# Pré-resolve plugins (fase de configuração) + dependências para cachear este
# layer. SEM "|| true": se a rede falhar aqui, o build deve quebrar AGORA em vez
# de gravar um cache incompleto que faz o bootJar seguinte falhar sem explicação.
RUN gradle --no-daemon dependencies

# O contrato fica FORA de ./backend e entra pelo contexto nomeado `contract`
# (compose: `additional_contexts`; à mão: `--build-context contract=./contract`).
# O `processResources` o embute no jar como /openapi.yaml, servido ao Swagger
# UI — e falha o build se ele não estiver aqui (`../contract` = /contract).
COPY --from=contract openapi.yaml /contract/openapi.yaml
COPY src ./src
RUN gradle --no-daemon clean bootJar

# ─── Runtime stage ────────────────────────────────────────────────────────
# JRE Alpine (~små) — imagem final enxuta, sem Gradle nem fontes.
# Tag FIXA + digest (issue #159), não a flutuante `21-jre-alpine`: o build fica
# reproduzível e uma imagem velha no cache local não passa despercebida.
# 21.0.13.1 é a primeira 21 corrigida da CVE-2026-114938 ("Java4Shell").
# O digest é o do índice multi-arch (amd64 + arm64). Para atualizar:
#   docker buildx imagetools inspect eclipse-temurin:<tag>
FROM eclipse-temurin:21.0.13.1_2-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime
WORKDIR /app

# Usuário não-root.
RUN addgroup -S app && adduser -S app -G app

COPY --from=build /workspace/build/libs/goalfather.jar app.jar
# Pack do mundo (issue #131): o seed do banco vazio monta o jogo a partir dele.
# Fica FORA de ./backend e entra pelo contexto nomeado `world` (compose:
# `additional_contexts`; à mão: `--build-context world=./data/world/v1`).
COPY --from=world . /app/world/v1
ENV WORLD_DATA_PATH=/app/world/v1
USER app

EXPOSE 8080

# Configuração via ambiente (profile prod lê DB_URL/DB_USER/DB_PASSWORD):
#   docker run -e SPRING_PROFILES_ACTIVE=prod -e DB_URL=... goalfather-backend
ENV SPRING_PROFILES_ACTIVE=""
# -XX:-UseBASE64Intrinsics (issue #159): defesa em profundidade contra a
# CVE-2026-114938, que está no intrínseco do JIT para java.util.Base64 em
# x86-64 com AVX-512 VBMI. Desligar o intrínseco faz o Base64 rodar em Java
# puro; o custo é desprezível (o app decodifica pouco Base64, basicamente o
# JWT). A flag existe em x86 e ARM, ao contrário de -XX:UseAVX=2, que impede a
# JVM de subir em ARM. Pode sair quando todo ambiente rodar JDK >= 21.0.13.1.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:-UseBASE64Intrinsics"

HEALTHCHECK --interval=30s --timeout=3s --start-period=40s \
    CMD wget -qO- http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
