# Build from the repository root:  docker build -f server/Dockerfile -t kbackup-server .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY gradle gradle
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY common common
COPY server server
# settings.gradle includes desktop-client; a stub project is enough for the server build
COPY desktop-client/build.gradle desktop-client/build.gradle
RUN chmod +x gradlew && ./gradlew --no-daemon :server:bootJar -x test

FROM eclipse-temurin:17-jre-noble
# mysql-client provides mysqldump for the self-backup
RUN apt-get update && apt-get install -y --no-install-recommends mysql-client && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/server/build/libs/server-*.jar /app/server.jar
ENV KBACKUP_STORAGE_ROOT=/storage \
    KBACKUP_SELF_BACKUP_DIR=/backup-self \
    KBACKUP_SETTINGS_DIR=/config \
    KBACKUP_DOWNLOADS_DIR=/downloads \
    KBACKUP_LOG_DIR=/logs
VOLUME ["/storage", "/backup-self", "/config", "/logs", "/downloads"]
EXPOSE 8080 8765
ENTRYPOINT ["java", "-jar", "/app/server.jar"]
