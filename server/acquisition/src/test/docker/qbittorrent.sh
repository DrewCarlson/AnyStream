#!/bin/bash
# Runs QBittorrentServerTest against a real qBittorrent and one that seeds for it. Needs Docker, and nothing leaves it.
#
#   server/acquisition/src/test/docker/qbittorrent.sh 5.3.2-1
#
# The argument is a tag of qbittorrentofficial/qbittorrent-nox. NAME, PORT and WORK (an own folder) can be set.
set -euo pipefail

version=${1:?"The version is missing, for example 5.3.2-1"}
project=$(cd "$(dirname "$0")/../../../../.." && pwd)
name=${NAME:-anystream-test-qbittorrent}
port=${PORT:-28180}
# Each run needs a new folder. Docker on a Mac doesn't notice soon enough when one was deleted and created again.
work=${WORK:-$project/server/acquisition/build/qbittorrent}/$version-$(date +%s)

cleanup() {
    docker rm --force "$name" "$name-seeder" >/dev/null 2>&1 || true
    docker network rm "$name" >/dev/null 2>&1 || true
}

start() {
    local container=$1 folder=$2 port=$3
    shift 3
    mkdir -p "$folder" "$work/config/$container/qBittorrent/config"
    # Finds other clients only when a test adds them. The login is admin with adminadmin.
    cat >"$work/config/$container/qBittorrent/config/qBittorrent.conf" <<CONFIG
[BitTorrent]
Session\\DHTEnabled=false
Session\\LSDEnabled=false
Session\\PeXEnabled=false
Session\\DefaultSavePath=/downloads
Session\\Port=6881
Session\\TempPath=/downloads/temp
Session\\TempPathEnabled=true
[Preferences]
WebUI\\Username=admin
WebUI\\Password_PBKDF2="@ByteArray(LcUuuGLBt/EdVIK+5OXJiw==:hnn+qrlOHqQoGNz0ieICrciBGotuiRqo4wdX5VmXBE4EsGwxTGNY+QyUDRDwoRCU2qpfKqVbU1tdK9XT/unNFg==)"
WebUI\\Port=$port
WebUI\\MaxAuthenticationFailCount=10000
CONFIG
    # A test restarts it by its API, so Docker has to start it again.
    docker run --detach --name "$container" --network "$name" --dns 127.0.0.1 --memory 1g --cpus 2 \
        --restart unless-stopped --publish "127.0.0.1:$port:$port" \
        --env QBT_LEGAL_NOTICE=confirm --env "QBT_WEBUI_PORT=$port" --env "PUID=$(id -u)" --env "PGID=$(id -g)" \
        --volume "$work/config/$container:/config" --volume "$folder:/downloads" "$@" \
        "qbittorrentofficial/qbittorrent-nox:$version" >/dev/null 2>&1
    curl --silent --output /dev/null --retry 60 --retry-delay 1 --retry-all-errors "http://127.0.0.1:$port"
}

cleanup
trap cleanup EXIT
docker network create "$name" >/dev/null
mkdir -p "$work/readonly"
start "$name" "$work/client" "$port" --volume "$work/readonly:/readonly:ro" --tmpfs /small:size=1m,mode=777
start "$name-seeder" "$work/seeder" $((port + 1))

export QBITTORRENT_TEST_URL="http://127.0.0.1:$port"
export QBITTORRENT_TEST_SEEDER_URL="http://127.0.0.1:$((port + 1))"
export QBITTORRENT_TEST_FOLDER="$work"
QBITTORRENT_TEST_PEER="$(docker inspect --format '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$name-seeder"):6881"
export QBITTORRENT_TEST_PEER
cd "$project"
./gradlew ${GRADLE_ARGS:-} :server:acquisition:test --rerun --tests '*QBittorrentServerTest*'
