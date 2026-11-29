# ---------- build ----------
# Imagens fixadas por digest (a tag pode ser republicada; o digest não). O Dependabot atualiza.
FROM eclipse-temurin:17-jdk-alpine@sha256:c4ca466f9ff25bdb4d28ff87199655c027d37b00226469e61d53f5fa11aae873 AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
# -C: checksum de cada artefato baixado precisa conferir. O Maven Central limita pedidos (429 Too Many Requests, já
# derrubou o CI): até 4 tentativas com espera crescente; o que já baixou fica no cache e não é pedido de novo.
RUN for i in 1 2 3 4; do ./mvnw -q -B -C dependency:go-offline && exit 0; echo "download falhou (tentativa $i)"; sleep $((i * 20)); done; exit 1
COPY src src
RUN ./mvnw -q -B -C -DskipTests package && cp target/agendai-*.jar /app.jar

# ---------- runtime: sem root ----------
FROM eclipse-temurin:17-jre-alpine@sha256:2b4113ae80e31f103b284dd3bc3e008add670cf8555417b5b289fa1128f2f0a3
# Correções de segurança do Alpine que a imagem oficial ainda não trouxe (o scan do CI barra HIGH/CRITICAL corrigíveis)
RUN apk upgrade --no-cache && addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=build --chown=app:app /app.jar app.jar
ENV SPRING_PROFILES_ACTIVE=prod \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health >/dev/null || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
