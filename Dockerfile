# The image Render builds and runs. Two stages: build the jar with JDK 21, then run it on a small JRE.

FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
# Dependencies first, so a code change doesn't download them all again.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 trivia
COPY --from=build /app/build/libs/*-SNAPSHOT.jar app.jar
USER trivia
# Render's free instances have 512 MB: keep the heap well inside it, and use the lean collector.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -Xss512k -XX:TieredStopAtLevel=1"
# Wi-Fi join links mean nothing in a container; the public address comes from RENDER_EXTERNAL_URL.
ENV TRIVIA_LAN_LINKS=false
EXPOSE 8080
CMD ["java", "-jar", "app.jar"]
