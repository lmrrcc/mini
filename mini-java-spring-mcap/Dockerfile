FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /build
COPY mvnw ./
COPY .mvn .mvn
COPY mini-java-spring-mcap mini-java-spring-mcap
RUN ./mvnw -B -ntp -q -f mini-java-spring-mcap/pom.xml -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache wget
COPY --from=builder /build/mini-java-spring-mcap/target/mini-java-spring-mcap-0.1.0.jar /opt/mini-java-spring-mcap.jar
ENV PORT=3001
EXPOSE 3001
ENTRYPOINT ["java", "-jar", "/opt/mini-java-spring-mcap.jar"]
