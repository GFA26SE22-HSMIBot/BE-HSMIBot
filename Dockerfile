FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./

# Resolve dependencies in their own layer. Docker reuses it on every deployment
# whose pom.xml is unchanged, so a source-only release no longer re-downloads the
# whole Maven repository on the VPS.
RUN chmod +x mvnw \
    && ./mvnw -B -ntp -DskipTests dependency:go-offline

COPY src src

RUN ./mvnw -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-jammy

ARG GIT_SHA=development
LABEL org.opencontainers.image.revision=$GIT_SHA

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:InitialRAMPercentage=20 -Djava.security.egd=file:/dev/./urandom"
WORKDIR /app

RUN useradd --system --home-dir /app --shell /usr/sbin/nologin hsmibot \
    && mkdir -p /app/var/private-faces /app/var/private-maps \
    && chown -R hsmibot:hsmibot /app

COPY --from=build --chown=hsmibot:hsmibot /workspace/target/*.jar /app/app.jar

USER hsmibot
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
