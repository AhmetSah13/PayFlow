# syntax=docker/dockerfile:1
# Shared image definition for every Spring Boot module. Select the module with --build-arg SERVICE=<module>.

FROM eclipse-temurin:21.0.13.1_2-jdk-noble AS build
ARG SERVICE
WORKDIR /workspace
COPY . .
# Normalise line endings in case the checkout used CRLF on Windows.
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    test -n "$SERVICE" \
    && ./mvnw -B -ntp -pl "$SERVICE" -am package -DskipTests \
    && cp "$SERVICE"/target/"$SERVICE"-*.jar /application.jar

FROM eclipse-temurin:21.0.13.1_2-jre-noble
RUN useradd --system --no-create-home --shell /usr/sbin/nologin payflow
WORKDIR /app
COPY --from=build /application.jar /app/application.jar
USER payflow
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
