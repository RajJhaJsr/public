FROM eclipse-temurin:17-jre
ARG APP=payment-app
WORKDIR /app
COPY ${APP}/target/${APP}-1.0.0-exec.jar /app/app.jar
USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8081 8082 8083
ENTRYPOINT ["java","-jar","/app/app.jar"]
