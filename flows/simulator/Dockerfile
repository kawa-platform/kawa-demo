FROM eclipse-temurin:25-jdk AS build
WORKDIR /build
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN ./mvnw -q -B dependency:go-offline
# Only the main sources: the image build neither compiles nor runs tests.
COPY src/main src/main
RUN ./mvnw -q -B -DskipTests package

FROM eclipse-temurin:25-jre
COPY --from=build /build/target/simulator.jar /app/simulator.jar
USER 1000
# Hundreds of Kafka clients in one small JVM.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65", "-XX:+UseSerialGC", "-Xss512k", "-jar", "/app/simulator.jar"]
