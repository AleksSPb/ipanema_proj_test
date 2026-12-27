FROM maven:3.9.11-amazoncorretto-25 AS build
WORKDIR /src
COPY pom.xml .
COPY config/ config/
COPY src/ src/
RUN mvn -B package -DskipTests

FROM amazoncorretto:25-al2023-headless
WORKDIR /app
COPY --from=build /src/target/booking-backend-*.jar /app/booking.jar
ENV LOG_PATH=/var/log/booking
RUN mkdir -p "$LOG_PATH"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/booking.jar"]
