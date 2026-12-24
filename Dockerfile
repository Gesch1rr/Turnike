FROM eclipse-temurin:25-jdk AS build
ARG MODULE=app
WORKDIR /workspace
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY app/pom.xml app/pom.xml
COPY fake-psp/pom.xml fake-psp/pom.xml
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -B -q -pl ${MODULE} -am dependency:go-offline
COPY app/src app/src
COPY fake-psp/src fake-psp/src
RUN ./mvnw -B -q -pl ${MODULE} -am -DskipTests package && cp ${MODULE}/target/${MODULE}-*.jar /workspace/application.jar

FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S app && adduser -S -D -H -G app app
WORKDIR /app
COPY --from=build --chown=app:app /workspace/application.jar /app/app.jar
USER app
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
