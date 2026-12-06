FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY mini-java-api mini-java-api
RUN printf '%s\n' '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><parent><groupId>com.cherrytest.mini</groupId><artifactId>mini-workspace</artifactId><version>0.1.0</version><relativePath>pom.xml</relativePath></parent><artifactId>mini-docker</artifactId><packaging>pom</packaging><modules><module>mini-java-api</module></modules></project>' > build.xml \
 && ./mvnw -B -ntp -q -f build.xml -DskipCherryTest -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache wget
COPY --from=builder /build/mini-java-api/target/mini-java-api.jar /opt/mini-java-api.jar
ENV MINI_JAVA_ADDR=0.0.0.0:3000
EXPOSE 3000
ENTRYPOINT ["java", "-jar", "/opt/mini-java-api.jar"]
