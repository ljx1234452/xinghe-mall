FROM node:22-alpine AS frontend-build

WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS java-build

WORKDIR /build
COPY pom.xml ./
COPY src/ ./src/
COPY --from=frontend-build /build/frontend/dist/ ./frontend/dist/
RUN mvn -B -DskipTests package && cp target/commerceai-*.jar /build/mall.jar

FROM eclipse-temurin:21-jre

WORKDIR /app
COPY --from=java-build /build/mall.jar ./mall.jar
USER 10001:10001
EXPOSE 8818
ENTRYPOINT ["java", "-jar", "/app/mall.jar"]
