# Builds either service. compose.yaml says which one with SERVICE.
FROM eclipse-temurin:21-jdk AS build
ARG SERVICE
WORKDIR /app
COPY . .
RUN --mount=type=cache,target=/root/.m2 sh ./mvnw -q -B -pl $SERVICE package -DskipTests

FROM eclipse-temurin:21-jre
ARG SERVICE
COPY --from=build /app/$SERVICE/target/*.jar /app.jar
USER nobody
CMD ["java", "-jar", "/app.jar"]
