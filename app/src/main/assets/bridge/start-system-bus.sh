#!/bin/sh
# The launcher stages /run/dbus for this session before dropping privileges.
bridge=/tmp/workspace-system
socket=/run/dbus/system_bus_socket
ready=/run/dbus/workspace.ready
notice() {
    reason=
    if [ "$#" -gt 1 ] && [ -r "$2" ]; then
        while IFS= read -r line || [ -n "$line" ]; do
            [ -z "$line" ] || reason=$line
        done < "$2"
    fi
    printf '\036WALDEN:%s\t%.256s\037' "$1" "$reason"
}
if ! command -v dbus-daemon >/dev/null; then
    notice DBUS_MISSING
    exec "$@"
fi
buslog=/run/dbus/walden-bus.log
dbus-daemon --config-file="$bridge/system-bus.conf" --nofork --nopidfile --nosyslog </dev/null >"$buslog" 2>&1 &
bus=$!
for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
    [ -S "$socket" ] && break
    kill -0 "$bus" 2>/dev/null || break
    sleep .05
done
if [ -S "$socket" ]; then
    export DBUS_SYSTEM_BUS_ADDRESS="unix:path=$socket"
    if ! command -v python3 >/dev/null; then
        notice DBUS_PYTHON_MISSING
        exec "$@"
    fi
    helperlog=/run/dbus/walden-status.log
    PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$bridge/dbus-fast.zip:$bridge/msgpack.zip" \
        python3 "$bridge/workspace-system.py" "$ready" </dev/null >"$helperlog" 2>&1 &
    helper=$!
    for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
        [ -f "$ready" ] && break
        kill -0 "$helper" 2>/dev/null || break
        sleep .05
    done
    if [ -f "$ready" ]; then
        notice DBUS_READY
    else
        notice DBUS_PROVIDERS_FAILED "$helperlog"
    fi
else
    notice DBUS_START_FAILED "$buslog"
fi
exec "$@"
