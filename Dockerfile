# Build stage
FROM maven:3.9-eclipse-temurin-24 AS build
WORKDIR /app

# Cache dependency downloads before copying source
COPY pom.xml .
COPY lib/ lib/
RUN mvn dependency:resolve -q

COPY src/ src/
RUN mvn package -DskipTests -q

# Runtime stage
FROM eclipse-temurin:24-jre
WORKDIR /app
COPY --from=build /app/target/SolarServer-1.0-SNAPSHOT.jar app.jar

ENTRYPOINT ["java", "-jar", "app.jar"]
