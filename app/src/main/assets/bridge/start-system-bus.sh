#!/bin/sh
# The launcher stages /run/dbus for this session before dropping privileges.
bridge=/tmp/workspace-system
socket=/run/dbus/system_bus_socket
ready=/run/dbus/workspace.ready
if ! command -v dbus-daemon >/dev/null; then
    echo "Workspace: private system D-Bus needs dbus-daemon" >&2
    exec "$@"
fi
dbus-daemon --config-file="$bridge/system-bus.conf" --nofork --nopidfile &
bus=$!
for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
    [ -S "$socket" ] && break
    kill -0 "$bus" 2>/dev/null || break
    sleep .05
done
if [ -S "$socket" ]; then
    export DBUS_SYSTEM_BUS_ADDRESS="unix:path=$socket"
    if ! command -v python3 >/dev/null; then
        echo "Workspace: Android state publication needs Python 3" >&2
        exec "$@"
    fi
    PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$bridge/dbus-fast.zip:$bridge/msgpack.zip"         python3 "$bridge/workspace-system.py" "$ready" &
    helper=$!
    for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
        [ -f "$ready" ] && break
        kill -0 "$helper" 2>/dev/null || break
        sleep .05
    done
else
    echo "Workspace: private system D-Bus could not start" >&2
fi
exec "$@"
