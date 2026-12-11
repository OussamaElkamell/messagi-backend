FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -q package -DskipTests \
    && java -Djarmode=tools -jar target/messenger-*.jar extract --layers --launcher --destination /app

FROM eclipse-temurin:17-jre
RUN groupadd --system app && useradd --system --gid app app \
    && mkdir -p /data/uploads && chown -R app:app /data
# Uploaded files (STORAGE_PROVIDER=local) go in /data/uploads: mount a volume at /data
# (docker-compose does; on Railway, attach a volume at /data). No VOLUME line: Railway rejects it.
WORKDIR /app
COPY --from=build /app/dependencies/ ./
COPY --from=build /app/spring-boot-loader/ ./
COPY --from=build /app/snapshot-dependencies/ ./
COPY --from=build /app/application/ ./
USER app
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=40s CMD wget -qO- http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
