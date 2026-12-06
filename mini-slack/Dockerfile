FROM eclipse-temurin:25-jdk-alpine@sha256:3fd2d245c4e0eba615fe366a71b8bd25f5db7104f53e4026b24bf508b880bd2a AS builder
WORKDIR /build
COPY . .
RUN ./mvnw -B -ntp verify

FROM builder AS offline-tests
ENTRYPOINT ["./mvnw", "-o", "-B", "-ntp"]
CMD ["verify"]

FROM eclipse-temurin:25-jre-alpine@sha256:3c0a9084927a221ccd1d007fcaf614465672c0af37aaa834c5184483afe56d61 AS runtime
WORKDIR /app
COPY --from=builder /build/target/mini-slack.jar /app/mini-slack.jar
COPY src/main/resources/fixtures /app/fixtures
ENV MINI_SLACK_ENV=test MINI_SLACK_BIND=0.0.0.0 MINI_SLACK_CONTAINER=true MINI_SLACK_PORT=8080
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=2s --timeout=3s --start-period=5s --retries=15 CMD ["java", "-jar", "/app/mini-slack.jar", "health"]
ENTRYPOINT ["java", "-jar", "/app/mini-slack.jar"]
