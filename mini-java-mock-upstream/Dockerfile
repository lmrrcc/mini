FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY mini-java-mock-upstream mini-java-mock-upstream
RUN printf '%s\n' '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><parent><groupId>com.cherrytest.mini</groupId><artifactId>mini-workspace</artifactId><version>0.1.0</version><relativePath>pom.xml</relativePath></parent><artifactId>mini-docker</artifactId><packaging>pom</packaging><modules><module>mini-java-mock-upstream</module></modules></project>' > build.xml \
 && ./mvnw -B -ntp -q -f build.xml -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache wget
COPY --from=builder /build/mini-java-mock-upstream/target/mini-java-mock-upstream.jar /opt/mini-java-mock-upstream.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/mini-java-mock-upstream.jar"]
