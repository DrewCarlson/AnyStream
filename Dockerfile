FROM azul/zulu-openjdk:21-latest AS build

COPY . /build-project
WORKDIR /build-project

RUN ./gradlew :client:web:jsBrowserProductionDist :server:application:installShadowDist -PbuildWebClient=false --console=plain --no-daemon

FROM eclipse-temurin:21-jre-resolute AS server

WORKDIR /app

ENV FFMPEG_VERSION=8.1.3-2
RUN apt-get update && apt-get install -y --no-install-recommends wget \
    && ARCH=$(dpkg --print-architecture) \
    && FFMPEG_MAJOR_VERSION=$(echo "$FFMPEG_VERSION" | cut -d'.' -f1)"_" \
    && FFMPEG_DEB="https://github.com/jellyfin/jellyfin-ffmpeg/releases/download/v${FFMPEG_VERSION}/jellyfin-ffmpeg${FFMPEG_MAJOR_VERSION}${FFMPEG_VERSION}-resolute_${ARCH}.deb" \
    && wget -O jellyfin-ffmpeg.deb "$FFMPEG_DEB" \
    && apt-get install -y --no-install-recommends ./jellyfin-ffmpeg.deb \
    && rm jellyfin-ffmpeg.deb \
    && apt-get clean && rm -rf /var/lib/apt/lists/*

ENV DATA_PATH=/app/storage/
ENV DATABASE_URL=/app/storage/anystream.db
ENV CONFIG_PATH=/app/storage/anystream.yml
ENV FFMPEG_PATH=/usr/lib/jellyfin-ffmpeg
# The encoders of AMD would convert colors themselves, which some cards do wrong
ENV AMD_DEBUG=noefc
ENV WEB_PATH=/app/client-web
ENV PORT=8888

# What the NVIDIA Container Toolkit brings into the container, other drivers are part of it.
ENV NVIDIA_VISIBLE_DEVICES=all
ENV NVIDIA_DRIVER_CAPABILITIES=compute,video,utility

COPY --from=build /build-project/server/application/build/install ./install/
COPY --from=build /build-project/client/web/build/vite/js/productionExecutable ./client-web/

COPY docker/entrypoint.sh ./

ARG PUID=1000
ARG PGID=1000
ARG user=anystream

# The user "ubuntu" of the base image has the same numbers.
RUN userdel --remove ubuntu \
    && groupadd --gid "$PGID" "$user" \
    && useradd --uid "$PUID" --gid "$PGID" --create-home --shell /bin/bash "$user" \
    && mkdir -p /app/storage \
    && chown "$PUID:$PGID" /app/storage
USER $user

# Backups before an update can take a while before the server answers.
HEALTHCHECK --interval=30s --timeout=10s --start-period=10m --retries=3 \
    CMD wget -q -O /dev/null "http://127.0.0.1:${PORT}/api/health" || exit 1

ENTRYPOINT ["./entrypoint.sh"]

# With Intel's OpenCL driver, which only exists for amd64
FROM server AS intel

ARG user=anystream

USER root
RUN apt-get update \
    && apt-get install -y --no-install-recommends intel-opencl-icd intel-opencl-icd-legacy \
    && apt-get clean && rm -rf /var/lib/apt/lists/*
USER $user

# What is built without a target
FROM server
