#!/bin/sh
# Starts the server. As root ("user: root"), it first looks up which groups may use the graphics hardware, which have
# other numbers on every computer, and continues as the normal user with these groups.
set -e

SERVER=/app/install/anystream-server/bin/anystream

if [ "$(id -u)" -ne 0 ]; then
    exec "$SERVER" "$@"
fi

groups=$(id -g anystream)
for device in /dev/dri/* /dev/dma_heap/* /dev/mpp_service /dev/rga /dev/mali0 /dev/video1[0-2]; do
    [ -c "$device" ] || continue
    group=$(stat -c %g "$device")
    # The group of root could do more than that.
    [ "$group" -eq 0 ] || groups="$groups,$group"
done

export HOME=/home/anystream
exec setpriv --reuid=anystream --regid=anystream --groups="$groups" "$SERVER" "$@"
