# Build stage
FROM maven:3.9-eclipse-temurin-24 AS build
WORKDIR /app

# Install local JAR into Maven repo so it is treated as a regular dependency
COPY lib/ lib/
RUN mvn install:install-file \
    -Dfile=lib/EasyModbusJavaClient.jar \
    -DgroupId=de.re.easymodbus \
    -DartifactId=EasyModbus \
    -Dversion=2.8.0 \
    -Dpackaging=jar \
    -q

# Cache remaining dependency downloads before copying source
COPY pom.xml .
RUN mvn dependency:resolve -q

COPY src/ src/
RUN mvn package -DskipTests -q

# Runtime stage
FROM eclipse-temurin:24-jre
WORKDIR /app
COPY --from=build /app/target/SolarServer-1.0-SNAPSHOT.jar app.jar

ENTRYPOINT ["java", "-jar", "app.jar"]
