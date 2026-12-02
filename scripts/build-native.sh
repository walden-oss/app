#!/usr/bin/env bash
set -euo pipefail

repo=$(cd -- "$(dirname -- "$0")/.." && pwd)
ndk=$2
app_package=$4
abi=${5:-arm64-v8a}
variant=${6:-debug}
compile_flags=(-O2)
link_flags=()
case "$variant" in
    debug) ;;
    release)
        compile_flags=(-O3 -DNDEBUG -ffunction-sections -fdata-sections -flto=thin)
        link_flags=(-flto=thin -Wl,--gc-sections)
        ;;
    *) echo "Unsupported native build variant: $variant" >&2; exit 2 ;;
esac
case "$abi" in
    arm64-v8a)   target=aarch64-linux-android; host=$target ;;
    armeabi-v7a) target=armv7a-linux-androideabi; host=arm-linux-androideabi ;;
    x86)         target=i686-linux-android; host=$target ;;
    x86_64)      target=x86_64-linux-android; host=$target ;;
    *) echo "Unsupported Android ABI: $abi" >&2; exit 2 ;;
esac
out=$1/$abi
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
: "${sdk:?Android SDK path is required}"
toolchain="$sdk/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
compiler="$toolchain/${target}34-clang"
cxx="$toolchain/${target}34-clang++"

mkdir -p "$out"
rm -f -- "$out"/libworkspace_*.so
native="$repo/app/src/main/cpp/rootless"
# These launchers implement ARM64-specific ptrace and seccomp behavior.
if [[ $abi == arm64-v8a ]]; then
    "$compiler" -std=c17 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -pie -Wl,-z,relro,-z,now \
        "-DWORKSPACE_PACKAGE_ID=\"$app_package\"" \
        "$repo/app/src/main/cpp/isolate.c" "$repo/app/src/main/cpp/isolate_mounts.c" \
        "$repo/app/src/main/cpp/isolate_policy.c" "$repo/app/src/main/cpp/isolate_rootfs.c" "$repo/app/src/main/cpp/shm_bridge.c" \
        "$repo/app/src/main/cpp/catalog_files.c" "$repo/app/src/main/cpp/proc_view.c" -o "$out/libwalden_isolate.so"
    "$compiler" -std=c17 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -shared -fPIC -ffreestanding -fno-stack-protector -nostdlib \
        "$repo/app/src/main/cpp/guest_exe.c" -o "$out/libwalden_guest_exe.so"

    "$compiler" -std=c17 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -fPIE -pie -Wl,-z,relro,-z,now \
        "$native/supervisor.c" "$native/syscalls.c" "$native/path.c" "$native/exec.c" "$native/proc.c" "$native/links.c" \
        "$native/archive_links.c" "$native/portable_links.c" "$native/ipc.c" "$native/queues.c" \
        -o "$out/libwalden_rootless.so"
    "$compiler" -std=c17 -Wall -Wextra -Werror -O2 -fPIE -ffreestanding -fno-stack-protector -nostdlib \
        -Wl,--no-dynamic-linker,-e,_start -pie "$native/loader.c" -o "$out/libwalden_elf.so"
fi
"$compiler" -std=c17 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -pie -DWALDEN_ARCHIVE_LINKS_STANDALONE \
    "$native/archive_links.c" "$native/portable_links.c" -o "$out/libwalden_archive_links.so"
"$compiler" -std=c17 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -pie -DWALDEN_CATALOG_STANDALONE \
    "$repo/app/src/main/cpp/catalog_files.c" -o "$out/libwalden_catalog.so"
stage=$(mktemp -d)
trap 'rm -rf -- "$stage"' EXIT
rm -f -- "$out/libandroid-support.so" "$out/libffi.so"
bash "$repo/scripts/build-proot.sh" "$compiler" "$out" "$3" "$stage" "$abi"

fetch_source() {
    printf 'Fetching %s\n' "$1"
    curl -fsSL --retry 2 "$1" -o "$stage/$2"
    printf '%s  %s\n' "$3" "$stage/$2" | sha256sum -c -
}
libffi_url='https://github.com/libffi/libffi/releases/download/v3.8.0/libffi-3.8.0.tar.gz'
# GitHub release assets redirect to expiring signed URLs. Avoid cached redirects on Actions.
if [[ -n ${GITHUB_RUN_ID:-} ]]; then
    libffi_url+="?download=1&run=$GITHUB_RUN_ID-${GITHUB_RUN_ATTEMPT:-1}"
fi
fetch_source "$libffi_url" libffi.tar.gz \
    7da3e2d9a171eb0a038f592ecad3ff2bb2550f3496d87b3b29ad0cf4430c0db4
fetch_source 'https://gitlab.freedesktop.org/wayland/wayland/-/releases/1.26.0/downloads/wayland-1.26.0.tar.xz' wayland.tar.xz \
    64176eaa46e4969903e286f8e5ef8331affc17fdf03ac9b58381d2b23162b7a3
tar -xzf "$stage/libffi.tar.gz" -C "$stage"
tar -xJf "$stage/wayland.tar.xz" -C "$stage"
ffi="$stage/libffi-3.8.0"
wayland="$stage/wayland-1.26.0"
(
    cd "$ffi"
    CC="$compiler" AR="$toolchain/llvm-ar" RANLIB="$toolchain/llvm-ranlib" CFLAGS="-O2 -fPIC" \
        CPPFLAGS="-DNO_JAVA_RAW_API" ./configure --host="$host" --disable-shared --enable-static --disable-docs --disable-raw-api \
        --disable-multi-os-directory --prefix="$stage/ffi-installed" > "$stage/ffi-configure.log"
    make -j2 install > "$stage/ffi-make.log"
)
cat > "$stage/config.h" <<'EOF'
#define HAVE_SYS_PRCTL_H 1
#define HAVE_ACCEPT4 1
#define HAVE_MKOSTEMP 1
#define HAVE_POSIX_FALLOCATE 1
#define HAVE_PRCTL 1
#define HAVE_MEMFD_CREATE 1
#define HAVE_MREMAP 1
#define HAVE_STRNDUP 1
#define HAVE_GETTID 1
#define HAVE_XUCRED_CR_PID 0
#define HAVE_BROKEN_MSG_CMSG_CLOEXEC 0
EOF
sed -e 's/@WAYLAND_VERSION@/1.26.0/g' -e 's/@WAYLAND_VERSION_MAJOR@/1/g' \
    -e 's/@WAYLAND_VERSION_MINOR@/26/g' -e 's/@WAYLAND_VERSION_MICRO@/0/g' \
    "$wayland/src/wayland-version.h.in" > "$stage/wayland-version.h"
cp -- "$stage/config.h" "$wayland/config.h"
host_expat=()
if [[ -n ${WORKSPACE_HOST_EXPAT:-} ]]; then
    host_expat=(-I"$WORKSPACE_HOST_EXPAT/include" -L"$WORKSPACE_HOST_EXPAT/lib/$(cc -dumpmachine)")
fi
scanner="$stage/wayland-scanner"
cc -O2 -I"$stage" -I"$wayland/src" "${host_expat[@]}" \
    "$wayland/src/scanner.c" "$wayland/src/wayland-util.c" -lexpat -o "$scanner"
core="$wayland/protocol/wayland.xml"
"$scanner" server-header "$core" "$stage/wayland-server-protocol.h"
"$scanner" server-header -c "$core" "$stage/wayland-server-protocol-core.h"
"$scanner" public-code "$core" "$stage/wayland-protocol.c"
"$compiler" "${compile_flags[@]}" "${link_flags[@]}" -shared -fPIC -fvisibility=hidden -include "$stage/config.h" \
    -I"$stage" -I"$wayland/src" -I"$stage/ffi-installed/include" \
    "$wayland/src/connection.c" "$wayland/src/wayland-os.c" "$wayland/src/wayland-util.c" \
    "$wayland/src/wayland-server.c" "$wayland/src/wayland-shm.c" "$wayland/src/event-loop.c" \
    "$stage/wayland-protocol.c" "$stage/ffi-installed/lib/libffi.a" -lm \
    -Wl,--exclude-libs,libffi.a,-soname,libwayland-server.so -o "$out/libwayland-server.so"
mkdir -p "$3"
install -m 644 "$ffi/LICENSE" "$3/libffi-LICENSE"
install -m 644 "$wayland/COPYING" "$3/wayland-LICENSE"

"$compiler" -std=c17 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -pie \
    "$repo/app/src/main/cpp/terminal.c" -o "$out/libwalden_pty.so"

curl -fsSL --retry 2 'https://www.leonerd.org.uk/code/libvterm/libvterm-0.3.3.tar.gz' -o "$stage/libvterm.tar.gz"
printf '%s  %s\n' 09156f43dd2128bd347cbeebe50d9a571d32c64e0cf18d211197946aff7226e0 "$stage/libvterm.tar.gz" | sha256sum -c -
tar -xzf "$stage/libvterm.tar.gz" -C "$stage"
vterm="$stage/libvterm-0.3.3"
patch -s -d "$vterm" -p1 < "$repo/scripts/libvterm-csi-leaders.patch"
patch -s -d "$vterm" -p1 < "$repo/scripts/libvterm-terminal-attributes.patch"
patch -s -d "$vterm" -p1 < "$repo/scripts/libvterm-image-cursor.patch"
patch -s -d "$vterm" -p1 < "$repo/scripts/libvterm-isolate-resize.patch"
for source in "$vterm"/src/*.c; do
    "$compiler" -std=c99 -D_GNU_SOURCE "${compile_flags[@]}" -fPIC -I"$vterm/include" -I"$vterm/src" \
        -c "$source" -o "$stage/libvterm-$(basename "$source" .c).o"
done
mkdir -p "$3"
install -m 644 "$vterm/LICENSE" "$3/libvterm-LICENSE"

protocols=${WORKSPACE_WAYLAND_PROTOCOLS:-/usr/share/wayland-protocols}
xdg="$protocols/stable/xdg-shell/xdg-shell.xml"
dmabuf=$(find "$protocols" -name linux-dmabuf-v1.xml -o -name linux-dmabuf-unstable-v1.xml | head -n 1)
"$scanner" server-header "$xdg" "$stage/xdg-shell-server.h"
"$scanner" private-code "$xdg" "$stage/xdg-shell.c"
decoration="$protocols/unstable/xdg-decoration/xdg-decoration-unstable-v1.xml"
"$scanner" server-header "$decoration" "$stage/xdg-decoration-server.h"
"$scanner" private-code "$decoration" "$stage/xdg-decoration.c"
text_input="$protocols/unstable/text-input/text-input-unstable-v3.xml"
"$scanner" server-header "$text_input" "$stage/text-input-v3-server.h"
"$scanner" private-code "$text_input" "$stage/text-input-v3.c"
"$scanner" server-header "$dmabuf" "$stage/linux-dmabuf-server.h"
"$scanner" private-code "$dmabuf" "$stage/linux-dmabuf.c"
"$compiler" -I"$wayland/src" -I"$stage" -fPIC -c "$stage/xdg-shell.c" -o "$stage/xdg-shell.o"
"$compiler" -I"$wayland/src" -I"$stage" -fPIC -c "$stage/xdg-decoration.c" -o "$stage/xdg-decoration.o"
"$compiler" -I"$wayland/src" -I"$stage" -fPIC -c "$stage/text-input-v3.c" -o "$stage/text-input-v3.o"
"$compiler" -I"$wayland/src" -I"$stage" -fPIC -c "$stage/linux-dmabuf.c" -o "$stage/linux-dmabuf.o"
cpp="$repo/app/src/main/cpp"
"$cxx" -std=c++20 -Wall -Wextra -Werror "${compile_flags[@]}" "${link_flags[@]}" -shared -fPIC -static-libstdc++ \
    -I"$wayland/src" -I"$stage" -I"$vterm/include" \
    "$cpp/display.cpp" "$cpp/vulkan_display.cpp" "$cpp/vulkan_ahb.cpp" "$cpp/vulkan_dmabuf.cpp" "$cpp/terminal_screen.cpp" "$cpp/terminal_graphics.cpp" "$cpp/terminal_renderer.cpp" \
    "$cpp/wayland_host.cpp" "$cpp/wayland_protocols.cpp" "$cpp/wayland_windows.cpp" "$cpp/wayland_selection.cpp" "$cpp/wayland_input.cpp" "$cpp/wayland_shm.cpp" "$cpp/wayland_ahb.cpp" "$cpp/wayland_memory.cpp" \
    "$stage/xdg-shell.o" "$stage/xdg-decoration.o" "$stage/text-input-v3.o" "$stage/linux-dmabuf.o" "$stage"/libvterm-*.o \
    -L"$out" -lwayland-server -landroid -lnativewindow -ljnigraphics -lz -lEGL -lGLESv3 -lvulkan -ldl -llog \
    -Wl,-rpath,'$ORIGIN' -Wl,-soname,libwalden.so -o "$out/libwalden.so"
mkdir -p "$3"
python3 "$repo/scripts/generate-keymap.py" > "$3/workspace-us.xkb"

# Optional guest Vulkan loaders. Keep their libc separate from Android's Bionic loader.
if [[ $abi == arm64-v8a ]]; then
    loaders="$3/guest-vulkan"
    mkdir -p "$loaders/glibc" "$loaders/glibc-legacy" "$loaders/musl"
    debian_loader=https://deb.debian.org/debian/pool/main/v/vulkan-loader
    fetch_source "$debian_loader/libvulkan1_1.4.309.0-1_arm64.deb" vulkan-gnu.deb \
        f5f576d8b9e5703702a9f3254c8c5d130bef17da9db4aecd46ba86cec7a08930
    fetch_source "$debian_loader/libvulkan1_1.3.239.0-1_arm64.deb" vulkan-gnu-legacy.deb \
        3a21d49fef3a9799a21ffd5faa5bd7a1bd35604417cd9f5cf74155afd3b5282e
    fetch_source 'https://dl-cdn.alpinelinux.org/alpine/v3.24/main/aarch64/vulkan-loader-1.4.347-r0.apk' vulkan-musl.apk \
        b6fc863a1d9f2f8d035bbcf49bf320f3e7212d4f402df80c7f893a4c6e2e0bc1
    "$toolchain/llvm-ar" p "$stage/vulkan-gnu.deb" data.tar.xz | tar -xOJf - \
        ./usr/lib/aarch64-linux-gnu/libvulkan.so.1.4.309 > "$loaders/glibc/libvulkan.so.1"
    "$toolchain/llvm-ar" p "$stage/vulkan-gnu-legacy.deb" data.tar.xz | tar -xOJf - \
        ./usr/lib/aarch64-linux-gnu/libvulkan.so.1.3.239 > "$loaders/glibc-legacy/libvulkan.so.1"
    "$toolchain/llvm-ar" p "$stage/vulkan-gnu.deb" data.tar.xz | tar -xOJf - \
        ./usr/share/doc/libvulkan1/copyright > "$loaders/COPYRIGHT"
    "$toolchain/llvm-ar" p "$stage/vulkan-gnu-legacy.deb" data.tar.xz | tar -xOJf - \
        ./usr/share/doc/libvulkan1/copyright > "$loaders/COPYRIGHT-legacy"
    tar --warning=no-unknown-keyword -xOzf "$stage/vulkan-musl.apk" usr/lib/libvulkan.so.1.4.347 \
        > "$loaders/musl/libvulkan.so.1"
fi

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

if [[ $variant == release ]]; then
    "$toolchain/llvm-strip" --strip-unneeded "$out/"*.so
fi
