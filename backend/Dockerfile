FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build

COPY settings-docker.xml /root/.m2/settings.xml
COPY pom.xml .
COPY src ./src
RUN mvn -B -T 1C clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN apk add --no-cache curl tzdata && \
    cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    echo "Asia/Shanghai" > /etc/timezone

COPY --from=builder /build/target/forgepulse-backend-1.0.0.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-XX:+UseG1GC", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
