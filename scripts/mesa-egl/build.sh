#!/usr/bin/env bash
set -euo pipefail

version=26.2.7
scripts=$(cd -- "$(dirname -- "$0")" && pwd)
output=$(realpath -m -- "${1:?Usage: bash build.sh OUTPUT_FILE}")
gallium="/usr/lib64/libgallium-$version.so"
[[ $(uname -m) == aarch64 && -r $gallium ]] || {
    echo "Build in a Fedora AArch64 environment with $gallium installed." >&2
    exit 1
}
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
cd "$work"
archive="mesa-$version.tar.xz"
curl -fLSs --retry 2 "https://archive.mesa3d.org/$archive" -o "$archive"
printf '%s  %s\n' 04294f75d22e9f61cd1e050206bc48b3d39366e788f1803a3368e3d5a872ce18 "$archive" | sha256sum -c -
tar -xf "$archive"
source="mesa-$version"
patch -d "$source" -p1 < "$scripts/wayland-zink-kopper.patch"
# The guest's Mesa package supplies Gallium. Build just the EGL vendor library.
sed -i "s|^  link_for_egl += libgallium_dri$|  link_args_for_egl += '$gallium'|" "$source/src/egl/meson.build"
meson setup build "$source" --buildtype=release --wrap-mode=nodownload \
    -Dplatforms=x11,wayland -Dgallium-drivers=zink,softpipe -Dvulkan-drivers=[] \
    -Dglx=disabled -Degl=enabled -Dglvnd=enabled -Dgbm=enabled -Dllvm=disabled \
    -Dgallium-va=disabled -Dvalgrind=disabled -Dlibunwind=disabled
ninja -C build src/egl/libEGL_mesa.so.0.0.0
install -m 0644 build/src/egl/libEGL_mesa.so.0.0.0 "$output"
