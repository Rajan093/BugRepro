# Sandbox image: one fresh container per run.
# Holds JDK 8/11/17/21, Maven, Gradle, the JUnit console launcher and Defects4J.
FROM eclipse-temurin:8-jdk-jammy AS jdk8
FROM eclipse-temurin:17-jdk-jammy AS jdk17
FROM eclipse-temurin:21-jdk-jammy AS jdk21
FROM maven:3.9-eclipse-temurin-21 AS maven
FROM gradle:8.10.2-jdk21 AS gradle

FROM eclipse-temurin:11-jdk-jammy
RUN apt-get update && apt-get install -y --no-install-recommends \
      git subversion perl cpanminus build-essential curl unzip ca-certificates \
      libdbi-perl libdbd-csv-perl \
    && rm -rf /var/lib/apt/lists/*

COPY --from=jdk8  /opt/java/openjdk /opt/jdk/8
COPY --from=jdk17 /opt/java/openjdk /opt/jdk/17
COPY --from=jdk21 /opt/java/openjdk /opt/jdk/21
RUN ln -s /opt/java/openjdk /opt/jdk/11
COPY --from=maven  /usr/share/maven /opt/maven
COPY --from=gradle /opt/gradle /opt/gradle

RUN curl -fsSL -o /opt/junit-console.jar \
    https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.11.4/junit-platform-console-standalone-1.11.4.jar

# Defects4J (needs Java 11 + Perl). init.sh downloads the project repositories.
# CI builds with WITH_DEFECTS4J=false to stay fast (the benchmark isn't run there).
ARG WITH_DEFECTS4J=true
RUN if [ "$WITH_DEFECTS4J" = "true" ]; then \
      git clone --depth 1 https://github.com/rjust/defects4j /opt/defects4j \
      && cd /opt/defects4j && cpanm --installdeps . && ./init.sh; \
    else mkdir -p /opt/defects4j/framework/bin; fi

ENV PATH=/opt/defects4j/framework/bin:/opt/maven/bin:/opt/gradle/bin:$PATH \
    TZ=America/Los_Angeles \
    MAVEN_OPTS="-Xmx1g"
WORKDIR /work
CMD ["sleep", "infinity"]
