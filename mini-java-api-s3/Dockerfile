FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY mini-java-api-s3 mini-java-api-s3
RUN printf '%s\n' '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><parent><groupId>com.cherrytest.mini</groupId><artifactId>mini-workspace</artifactId><version>0.1.0</version><relativePath>pom.xml</relativePath></parent><artifactId>mini-docker</artifactId><packaging>pom</packaging><modules><module>mini-java-api-s3</module></modules></project>' > build.xml \
 && ./mvnw -B -ntp -q -f build.xml -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache wget
COPY --from=builder /build/mini-java-api-s3/target/mini-java-api-s3.jar /opt/mini-java-api-s3.jar
ENV MINI_S3_API_ADDR=0.0.0.0:3200 MINI_S3_FILE=/data/mini-s3.db
VOLUME /data
EXPOSE 3200
ENTRYPOINT ["java", "-jar", "/opt/mini-java-api-s3.jar"]
