# PayFlow server image used by docker-compose (PRD 7.7 reference setup).
FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app
COPY target/payflow-server-1.0.0.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:+UseZGC", "-jar", "app.jar"]
