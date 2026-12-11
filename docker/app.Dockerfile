# BugRepro app: web UI + CLI. Reuses the Maven/JDK 21 base image already cached locally.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM maven:3.9-eclipse-temurin-21
# Docker CLI only (talks to the host's Docker through the mounted socket to start sandbox containers).
COPY --from=docker:27-cli /usr/local/bin/docker /usr/local/bin/docker
WORKDIR /app
COPY --from=build /src/target/bugrepro.jar /app/bugrepro.jar
ENV BUGREPRO_DATA=/data BUGREPRO_EVAL=/app/eval BUGREPRO_EXAMPLES=/app/examples
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/bugrepro.jar"]
