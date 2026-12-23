FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app

COPY pom.xml .
RUN mvn -q -DskipTests dependency:go-offline

COPY src src
RUN mvn clean package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app

# the app only reads its jar and writes to /tmp; root owns the jar, so the process cannot replace it
RUN useradd --system --uid 10001 --no-create-home --shell /usr/sbin/nologin paygenix
COPY --from=build /app/target/*.jar app.jar
USER 10001

EXPOSE 8000

ENTRYPOINT ["java", "-jar", "app.jar"]
