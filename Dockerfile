# Chronus container image.
# Stage 1 builds the jar with Maven; stage 2 runs it on a slim Java runtime.
# Both base images are pinned (tag@digest): Maven 3.9.16 on JDK 21, Temurin JRE 21.0.13.1+2.

FROM maven:3.9.16-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS build
WORKDIR /src
COPY pom.xml .
COPY src ./src
# The cache mount keeps downloaded dependencies between builds.
RUN --mount=type=cache,target=/root/.m2 mvn -q -B package

FROM eclipse-temurin:21.0.13.1_2-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
RUN useradd --system --no-create-home chronus \
    && mkdir /data && chown chronus /data
COPY --from=build /src/target/chronus.jar /opt/chronus/chronus.jar
USER chronus
# chronus.toml is read from (and on first start written to) /data.
# Mount a volume there to edit it; environment variables override it.
WORKDIR /data
EXPOSE 25565
ENTRYPOINT ["java", "-jar", "/opt/chronus/chronus.jar"]
