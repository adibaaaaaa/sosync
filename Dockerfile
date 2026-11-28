# SOSync — production image. Build: docker build -t sosync .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY src src
RUN javac -encoding UTF-8 -d out -sourcepath src src/sosync/Main.java

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/out out
COPY web web
# Data lives on a mounted volume so it survives redeploys.
ENV PORT=8080 \
    DATA_FILE=/data/sosync.json \
    TRUST_PROXY=true \
    SEED_DEMO=false
# Runs as root because Fly/Render mount volumes root-owned; the JVM needs to write there.
RUN mkdir -p /data
VOLUME ["/data"]
EXPOSE 8080
CMD ["java", "-XX:MaxRAMPercentage=75", "-Dsosync.home=/app", "-cp", "out", "sosync.Main"]
