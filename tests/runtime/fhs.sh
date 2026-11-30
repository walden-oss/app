#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Run inside an expendable Alpine, Fedora or Ubuntu session.
set -eu

require() {
    printf '%s\n' "Checking $1"
    shift
    "$@"
}

for directory in / /bin /usr/bin /etc /var /dev /proc /tmp /run; do
    require "$directory" test -d "$directory"
done
require 'guest identity' id
require 'root filesystem accounting' df -P /
require 'process executable' test -L /proc/self/exe
require 'directory descriptors' test -d /dev/fd
require 'no Android mounts' sh -c 'test ! -e /dev/block && test ! -e /system && test ! -e /vendor'
require 'no host filesystem mount' test ! -e /host-rootfs
require 'no Termux executable directory' test ! -e /data/data/com.termux/files/usr/bin

name=$(mktemp -d /var/tmp/walden-fhs.XXXXXX)
trap 'rm -rf "$name"' EXIT HUP INT TERM
printf 'pipe\n' > "$name/stream"
test "$(cat "$name/stream" | cat /dev/stdin)" = pipe
test "$(cat "$name/stream" | cat /dev/fd/0)" = pipe

printf 'old\n' > "$name/original"
ln "$name/original" "$name/alias"
test "$(stat -c %i "$name/original")" = "$(stat -c %i "$name/alias")"
test "$(stat -c %h "$name/alias")" -ge 2
printf 'new\n' > "$name/alias"
test "$(cat "$name/original")" = new
mv "$name/original" "$name/renamed"
rm "$name/alias"
test "$(cat "$name/renamed")" = new
mkfifo "$name/fifo"
test -p "$name/fifo"

if command -v ps >/dev/null; then
    sleep 30 &
    child=$!
    ps -e -o pid= > "$name/pids"
    kill "$child"
    wait "$child" 2>/dev/null || :
    require 'session process listing' grep -Eq "^[[:space:]]*$child$" "$name/pids"
fi
if command -v rpm >/dev/null; then
    require 'RPM database' rpm -q bash
elif command -v apk >/dev/null; then
    require 'APK database' apk info --exists busybox
elif command -v dpkg-query >/dev/null; then
    require 'dpkg database' dpkg-query -W dash
fi
printf 'FHS smoke checks passed\n'
