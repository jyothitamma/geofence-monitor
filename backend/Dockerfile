# Runtime image for the backend. The jar is built before (backend/mvnw package) so that the image
# build needs no network beyond the base image - the same build works inside an air-gapped site
# with a local registry mirror (see README, "Building inside the air gap").
# eclipse-temurin JRE 21.0.13.1+2, pinned by digest
FROM eclipse-temurin:21-jre@sha256:deee19a121792ea973a52def16ed7c845f981a594df0d6a2720023b0d1ea256b

RUN groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid app --no-create-home app \
 && mkdir -p /app /run/geofence-secrets && chown app:app /run/geofence-secrets
COPY target/geofence-backend.jar /app/app.jar

USER 10001
ENV TZ=UTC \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -Duser.timezone=UTC -Djava.security.egd=file:/dev/urandom"
EXPOSE 8080 8081
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
