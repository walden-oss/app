#!/usr/bin/env bash
set -euo pipefail

repo=$(cd -- "$(dirname -- "$0")/.." && pwd)
out=$1/arm64-v8a
ndk=$2
app_package=$4
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
: "${sdk:?Android SDK path is required}"
compiler="$sdk/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android34-clang"

mkdir -p "$out"
"$compiler" -std=c17 -Wall -Wextra -Werror -O2 -pie -Wl,-z,relro,-z,now \
    "-DWORKSPACE_PACKAGE_ID=\"$app_package\"" \
    "$repo/app/src/main/cpp/isolate.c" "$repo/app/src/main/cpp/shm_bridge.c" \
    "$repo/app/src/main/cpp/proc_view.c" -o "$out/libworkspace_isolate.so"
"$compiler" -std=c17 -Wall -Wextra -Werror -O2 -shared -fPIC -ffreestanding -fno-stack-protector -nostdlib \
    "$repo/app/src/main/cpp/guest_exe.c" -o "$out/libworkspace_guest_exe.so"

stage=$(mktemp -d)
trap 'rm -rf -- "$stage"' EXIT
origin=${WORKSPACE_PACKAGE_MIRROR:-https://packages.termux.dev/apt/termux-main}
fetch() {
    curl -fsSL --retry 2 "$origin/$1" -o "$stage/package.deb"
    printf '%s  %s\n' "$2" "$stage/package.deb" | sha256sum -c -
    dpkg-deb -x "$stage/package.deb" "$stage/extracted"
}
fetch pool/main/p/proot/proot_5.1.107.102_aarch64.deb \
    10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030
fetch pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb \
    556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7
fetch pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb \
    0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6
fetch pool/main/libw/libwayland/libwayland_1.26.0_aarch64.deb \
    f03ea02f7d523399514e2463c5459dab234b802bbda41a61c0340b4011dc773d
fetch pool/main/libf/libffi/libffi_3.8.2_aarch64.deb \
    24e32ef321a2c8969cece066422d94928b1062f8fb4ed44b2e3d55bd85903863
fetch pool/main/liba/libandroid-support/libandroid-support_29-1_aarch64.deb \
    f2f145d6135ad4843ac9670153be3e3944dc1e6f1736d46d2306c28f2b86f517
from="$stage/extracted/data/data/com.termux/files/usr"
install -m 755 "$from/bin/proot" "$out/libworkspace_proot.so"
install -m 755 "$from/libexec/proot/loader" "$out/libworkspace_proot_loader.so"
install -m 755 "$from/lib/libtalloc.so.2" "$out/libworkspace_talloc.so"
install -m 755 "$from/lib/libandroid-shmem.so" "$out/libandroid-shmem.so"
for library in libwayland-server.so libandroid-support.so libffi.so; do
    install -m 755 "$from/lib/$library" "$out/$library"
    patchelf --set-rpath '$ORIGIN' "$out/$library"
done
patchelf --set-soname libworkspace_talloc.so "$out/libworkspace_talloc.so"
patchelf --replace-needed libtalloc.so.2 libworkspace_talloc.so "$out/libworkspace_proot.so"
for binary in libworkspace_proot.so libworkspace_talloc.so libandroid-shmem.so; do
    patchelf --set-rpath '$ORIGIN' "$out/$binary"
done

cxx="$sdk/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android34-clang++"
"$cxx" -std=c++20 -Wall -Wextra -Werror -O2 -shared -fPIC -static-libstdc++ \
    "$repo/app/src/main/cpp/display.cpp" "$repo/app/src/main/cpp/vulkan_display.cpp" "$repo/app/src/main/cpp/vulkan_ahb.cpp" \
    -landroid -lnativewindow -lEGL -lGLESv2 -lvulkan -ldl \
    -o "$out/libworkspace_display.so"
"$compiler" -std=c17 -Wall -Wextra -Werror -O2 -pie \
    "$repo/app/src/main/cpp/terminal.c" -o "$out/libworkspace_pty.so"

curl -fsSL --retry 2 'https://www.leonerd.org.uk/code/libvterm/libvterm-0.3.3.tar.gz' -o "$stage/libvterm.tar.gz"
printf '%s  %s\n' 09156f43dd2128bd347cbeebe50d9a571d32c64e0cf18d211197946aff7226e0 "$stage/libvterm.tar.gz" | sha256sum -c -
tar -xzf "$stage/libvterm.tar.gz" -C "$stage"
vterm="$stage/libvterm-0.3.3"
patch -s -d "$vterm" -p1 < "$repo/scripts/libvterm-csi-leaders.patch"
for source in "$vterm"/src/*.c; do
    "$compiler" -std=c99 -D_GNU_SOURCE -O2 -fPIC -I"$vterm/include" -I"$vterm/src" \
        -c "$source" -o "$stage/libvterm-$(basename "$source" .c).o"
done
"$cxx" -std=c++20 -O2 -shared -fPIC -static-libstdc++ -I"$vterm/include" \
    "$repo/app/src/main/cpp/terminal_screen.cpp" "$stage"/libvterm-*.o -o "$out/libworkspace_terminal.so"
mkdir -p "$3"
install -m 644 "$vterm/LICENSE" "$3/libvterm-LICENSE"

protocols=${WORKSPACE_WAYLAND_PROTOCOLS:-/usr/share/wayland-protocols}
xdg="$protocols/stable/xdg-shell/xdg-shell.xml"
dmabuf=$(find "$protocols" -name linux-dmabuf-v1.xml -o -name linux-dmabuf-unstable-v1.xml | head -n 1)
wayland-scanner server-header "$xdg" "$stage/xdg-shell-server.h"
wayland-scanner private-code "$xdg" "$stage/xdg-shell.c"
text_input="$protocols/unstable/text-input/text-input-unstable-v3.xml"
wayland-scanner server-header "$text_input" "$stage/text-input-v3-server.h"
wayland-scanner private-code "$text_input" "$stage/text-input-v3.c"
wayland-scanner server-header "$dmabuf" "$stage/linux-dmabuf-server.h"
wayland-scanner private-code "$dmabuf" "$stage/linux-dmabuf.c"
"$compiler" -I"$from/include" -fPIC -c "$stage/xdg-shell.c" -o "$stage/xdg-shell.o"
"$compiler" -I"$from/include" -fPIC -c "$stage/text-input-v3.c" -o "$stage/text-input-v3.o"
"$compiler" -I"$from/include" -fPIC -c "$stage/linux-dmabuf.c" -o "$stage/linux-dmabuf.o"
"$cxx" -std=c++20 -Wall -Wextra -Werror -O2 -shared -fPIC -static-libstdc++ \
    -I"$from/include" -I"$stage" "$repo/app/src/main/cpp/wayland_host.cpp" "$repo/app/src/main/cpp/wayland_ahb.cpp" \
    "$repo/app/src/main/cpp/wayland_memory.cpp" \
    "$stage/xdg-shell.o" "$stage/text-input-v3.o" "$stage/linux-dmabuf.o" -L"$out" -lwayland-server -landroid -lnativewindow -ldl -llog \
    -Wl,-rpath,'$ORIGIN' \
    -o "$out/libworkspace_wayland.so"
mkdir -p "$3"
python3 "$repo/scripts/generate-keymap.py" > "$3/workspace-us.xkb"

curl -fsSL --retry 2 'https://files.pythonhosted.org/packages/4c/5b/ce64b8788c10a8bd313c8638b28be5dccdd5c2daf14839f23aff37e0b39d/dbus_fast-5.2.0.tar.gz' -o "$stage/dbus-fast.tar.gz"
printf '%s  %s\n' a4a5dddc04b1ade5eb7650d791e2f6fb7c1334595593473914e78a2526ecddda "$stage/dbus-fast.tar.gz" | sha256sum -c -
tar -xzf "$stage/dbus-fast.tar.gz" -C "$stage" dbus_fast-5.2.0/src/dbus_fast dbus_fast-5.2.0/LICENSE
python3 - "$stage/dbus_fast-5.2.0" "$3/dbus-fast.zip" <<'PY'
from pathlib import Path
from sys import argv
from zipfile import ZIP_DEFLATED, ZipFile

root = Path(argv[1])
source = root / "src"
with ZipFile(argv[2], "w", ZIP_DEFLATED, strict_timestamps=False) as binary:
    for file in sorted((source / "dbus_fast").rglob("*.py")):
        binary.write(file, file.relative_to(source))
    binary.write(root / "LICENSE", "dbus_fast/LICENSE")
PY

curl -fsSL --retry 2 'https://files.pythonhosted.org/packages/4d/f2/bfb55a6236ed8725a96b0aa3acbd0ec17588e6a2c3b62a93eb513ed8783f/msgpack-1.1.2.tar.gz' -o "$stage/msgpack.tar.gz"
printf '%s  %s\n' 3b60763c1373dd60f398488069bcdc703cd08a711477b5d480eecc9f9626f47e "$stage/msgpack.tar.gz" | sha256sum -c -
tar -xzf "$stage/msgpack.tar.gz" -C "$stage" msgpack-1.1.2/msgpack msgpack-1.1.2/COPYING
python3 - "$stage/msgpack-1.1.2" "$3/msgpack.zip" <<'PY'
from pathlib import Path
from sys import argv
from zipfile import ZIP_DEFLATED, ZipFile

source = Path(argv[1])
with ZipFile(argv[2], "w", ZIP_DEFLATED, strict_timestamps=False) as binary:
    for file in sorted((source / "msgpack").rglob("*.py")):
        binary.write(file, file.relative_to(source))
PY
install -m 644 "$stage/msgpack-1.1.2/COPYING" "$3/msgpack-LICENSE"
