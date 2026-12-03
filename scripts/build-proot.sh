#!/usr/bin/env bash
set -euo pipefail

repo=$(cd -- "$(dirname -- "$0")/.." && pwd)
compiler=$1
out=$2
assets=$3
stage=$4/proot-build
abi=${5:-arm64-v8a}
case "$abi" in
    arm64-v8a)
        package_arch=aarch64
        talloc_sha=556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7
        shmem_sha=0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6
        ;;
    armeabi-v7a)
        package_arch=arm
        talloc_sha=98ace4f1fcbb04b75e859a12b689a9ae4ac91ff8fd34ab221e5359c95ba47f52
        shmem_sha=5832fd11dca9be2a288dd8fbc2b2799b289c812c7a8764f1f8234c425aa64ce5
        ;;
    x86)
        package_arch=i686
        talloc_sha=7994c6c6ec74a117630f5e8e88273bd701c4e475e638b69826879a32916f5e64
        shmem_sha=e9ccecee1aeed7dd70ac93bf44a6ba1bf6d4cb9559aabeb086acdc89accb4ba4
        ;;
    x86_64)
        package_arch=x86_64
        talloc_sha=b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530
        shmem_sha=ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797
        ;;
    *) echo "Unsupported Android ABI: $abi" >&2; exit 2 ;;
esac
mkdir -p "$stage" "$assets"
toolchain=$(dirname "$compiler")
mirror=${WORKSPACE_PACKAGE_MIRROR:-https://packages.termux.dev/apt/termux-main}

download() {
    if ! curl -fsSL --retry 2 "$1" -o "$stage/$2"; then
        [[ -n ${4:-} ]] || return 1
        curl -fsSL --retry 2 "$4" -o "$stage/$2"
    fi
    printf '%s  %s\n' "$3" "$stage/$2" | sha256sum -c -
}

download https://codeload.github.com/termux/proot/zip/refs/tags/v5.1.107.102 proot.zip \
    30d12a6e2cc4147123756ff58edea262d3083bbc238c12d0ab9b39e3d1c40852
download "$mirror/pool/main/libt/libtalloc/libtalloc_2.5.0_${package_arch}.deb" libtalloc.deb "$talloc_sha"
download "$mirror/pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_${package_arch}.deb" libandroid-shmem.deb "$shmem_sha"
download https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz talloc-2.5.0.tar.gz \
    912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007 \
    https://ftp2.osuosl.org/pub/blfs/conglomeration/talloc/talloc-2.5.0.tar.gz
download https://codeload.github.com/termux/libandroid-shmem/tar.gz/refs/tags/v0.7 libandroid-shmem-0.7.tar.gz \
    1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867

dpkg-deb -x "$stage/libtalloc.deb" "$stage/dependencies"
dpkg-deb -x "$stage/libandroid-shmem.deb" "$stage/dependencies"
python3 -m zipfile -e "$stage/proot.zip" "$stage"
source="$stage/proot-5.1.107.102"
from="$stage/dependencies/data/data/com.termux/files/usr"

if [[ -s "$repo/scripts/proot-walden.patch" ]]; then
    patch -s -d "$source" -p1 < "$repo/scripts/proot-walden.patch"
fi
patch -sl -d "$source" -p1 < "$repo/scripts/proot-diagnostics.patch"
CC="$compiler" STRIP="$toolchain/llvm-strip" OBJCOPY="$toolchain/llvm-objcopy" \
    OBJDUMP="$toolchain/llvm-objdump" CPPFLAGS="-I$from/include -DARG_MAX=131072 -DVERSION=\\\"5.1.107.102\\\"" \
    LDFLAGS="-L$from/lib -Wl,-z,max-page-size=16384" \
    make -C "$source/src" -j2 PROOT_WITH_LIBANDROID_SHMEM=true PROOT_UNBUNDLE_LOADER=/nonexistent proot

install -m 755 "$source/src/proot" "$out/libwalden_proot.so"
install -m 755 "$source/src/loader/loader" "$out/libwalden_proot_loader.so"
install -m 755 "$from/lib/libtalloc.so.2" "$out/libwalden_talloc.so"
install -m 755 "$from/lib/libandroid-shmem.so" "$out/libandroid-shmem.so"
patchelf --set-soname libwalden_talloc.so "$out/libwalden_talloc.so"
patchelf --replace-needed libtalloc.so.2 libwalden_talloc.so "$out/libwalden_proot.so"
for library in libwalden_proot.so libwalden_talloc.so libandroid-shmem.so; do
    patchelf --set-rpath '$ORIGIN' "$out/$library"
done
"$compiler" -std=c17 -Wall -Wextra -Werror -O2 -fPIE -fomit-frame-pointer -ffreestanding -fno-stack-protector -nostdlib \
    -Wl,--no-dynamic-linker,-e,_start -pie "$repo/app/src/main/cpp/proot_probe.c" -o "$out/libwalden_proot_probe.so"
"$compiler" -std=c17 -Wall -Wextra -Werror -O2 -shared -fPIC     "$repo/app/src/main/cpp/proot_links.c" -o "$out/libwalden_proot_links.so"
install -m 644 "$source/COPYING" "$assets/proot-COPYING"
mkdir -p "$stage/source"
install -m 644 "$stage/proot.zip" "$stage/talloc-2.5.0.tar.gz" "$stage/libandroid-shmem-0.7.tar.gz" \
    "$repo/scripts/proot-walden.patch" "$repo/scripts/proot-diagnostics.patch" "$repo/scripts/build-proot.sh" "$stage/source/"
tar -czf "$assets/termux-proot-source.tar.gz" -C "$stage/source" .
