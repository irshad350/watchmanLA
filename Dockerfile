FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY src src
RUN ./mvnw -B -q package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 watchman && mkdir /data /logs && chown watchman /data
COPY --from=build /src/target/watchman-la.jar /app/watchman-la.jar
USER watchman
# Containers must listen on all addresses; this keeps the Host check on all the same.
ENV WATCHMAN_ALLOWED_HOSTS=localhost
EXPOSE 7070
VOLUME /data
ENTRYPOINT ["java", "-jar", "/app/watchman-la.jar", "--host", "0.0.0.0", "--data", "/data/watchman.db"]
