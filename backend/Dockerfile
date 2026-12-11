# Build stage
FROM gradle:8.14.3-jdk21 AS build
WORKDIR /home/gradle/src
COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
RUN gradle installDist --no-daemon

# Runtime stage
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S suiter && adduser -S suiter -G suiter
COPY --from=build /home/gradle/src/build/install/suiter-backend /app
RUN chown -R suiter:suiter /app
USER suiter

ENV PORT=8080
ENV JAVA_OPTS="-XX:MaxRAMPercentage=65.0 -XX:+UseSerialGC"
EXPOSE 8080

CMD ["/app/bin/suiter-backend"]
