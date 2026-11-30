FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd -r -u 1001 appuser
COPY --from=build /app/target/*.jar app.jar
# ffprobe (ffmpeg package) is required for UC-74 video metadata extraction; its absence is
# handled gracefully at runtime (publishes without duration), but installing it here means
# a real deploy gets real durations.
RUN apt-get update && apt-get install -y --no-install-recommends curl ffmpeg && rm -rf /var/lib/apt/lists/*
# Pre-create the storage mount point owned by appuser: Docker initializes a fresh named
# volume from whatever already exists at the mount path in the image, ownership included.
# Without this, docker-compose.yml's unicloud_storage volume mounts as root:root and every
# file write (uploads, DemoDataSeeder) fails with AccessDeniedException under a non-root user.
RUN mkdir -p /var/unicloud/storage && chown -R appuser:appuser /var/unicloud/storage
USER appuser
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
