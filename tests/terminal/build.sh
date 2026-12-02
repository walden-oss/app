#!/usr/bin/env bash
set -euo pipefail

# Run in Termux on Android 14 or newer, using clang.
root=$(cd -- "$(dirname -- "$0")/../.." && pwd)
stage=$(mktemp -d)
trap 'rm -rf -- "$stage"' EXIT
curl -fsSL --retry 2 'https://www.leonerd.org.uk/code/libvterm/libvterm-0.3.3.tar.gz' -o "$stage/vterm.tar.gz"
printf '%s  %s\n' 09156f43dd2128bd347cbeebe50d9a571d32c64e0cf18d211197946aff7226e0 "$stage/vterm.tar.gz" | sha256sum -c -
tar -xzf "$stage/vterm.tar.gz" -C "$stage"
vterm="$stage/libvterm-0.3.3"
for patch in csi-leaders terminal-attributes image-cursor isolate-resize; do
    patch -s -d "$vterm" -p1 < "$root/scripts/libvterm-$patch.patch"
done
target="$(clang -dumpmachine | sed -E 's/[0-9]+$//')34"
for path in "$vterm"/src/*.c; do
    clang --target="$target" -std=c99 -D_GNU_SOURCE -O2 -I"$vterm/include" -I"$vterm/src" \
        -c "$path" -o "$stage/$(basename "$path" .c).o"
done
clang++ --target="$target" -std=c++20 -O2 -Wall -Wextra -Werror -I"$vterm/include" \
    "$root/tests/terminal/native.cpp" "$root/app/src/main/cpp/terminal_graphics.cpp" \
    "$stage"/*.o -L/system/lib64 -ljnigraphics -lz -o "$stage/test"
"$stage/test"
