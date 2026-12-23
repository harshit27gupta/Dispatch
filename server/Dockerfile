FROM eclipse-temurin:21-jdk AS build
WORKDIR /app/server
COPY server/.mvn .mvn
COPY server/mvnw server/pom.xml ./
COPY server/src src
COPY ui/live /app/ui/live
RUN ./mvnw -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/server/target/dispatch-server-0.1.0-SNAPSHOT.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
