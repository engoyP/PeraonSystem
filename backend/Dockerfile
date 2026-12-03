FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /source
COPY pom.xml .
RUN mvn -B -DskipTests dependency:go-offline
COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre
RUN groupadd --system peraon && useradd --system --gid peraon peraon \
    && install -d -o peraon -g peraon /var/lib/peraon/files
WORKDIR /opt/peraon
COPY --from=build /source/target/peraon-platform.jar ./app.jar
USER peraon
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
