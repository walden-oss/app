# Development

Build on a Linux host with JDK 17, Gradle 9.4.1, Android SDK platform
`android-37.0`, build tools 36.0.0 and NDK 29.0.14206865. The APK targets
ARM64. The following commands install the Debian or Ubuntu host dependencies and build the APK.

```sh
sudo apt-get install build-essential curl dpkg-dev libexpat1-dev patchelf patch wayland-protocols libxkbcommon0 xkb-data python3
gradle :app:assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. Reinstalling
over an existing Walden installation requires the same signing key.
The older development APK uses a separate Android application ID, even
when both APKs share a signing key. CI runs the same build in
[Build Workspace APK](../.github/workflows/build.yml).

Walden uses [Semantic Versioning](https://semver.org/) at release milestones.
Commits between milestones share the release line, and Android’s
`versionCode` increases when that line changes.

## Code map

| Area | Code |
| --- | --- |
| Rootfs and settings | `store/` handles image checksums, install checkpoints, container metadata and settings overrides. |
| Session lifecycle | `runtime/` builds commands for Chroot and PRoot. The native Chroot runner checks the application ID and UID before opening app storage. |
| Wayland and Android surfaces | `display/` and `app/src/main/cpp/wayland_*` handle output, buffers, input and the Wayland protocols. |
| Device IPC | `bridge/` serves Android devices, status and clipboard. Linux-side clients live in `app/src/main/assets/bridge/`. |
| Terminal and UI | `terminal/` handles the terminal view, and `ui/` contains the Material 3 Expressive screens. |

The UI uses [Material 3 Expressive](https://m3.material.io/blog/building-with-m3-expressive) and switches between bottom and side navigation as the window grows.

The Chroot runner uses a private mount namespace, detaches the old root,
and mounts a curated set of character devices. It limits process
visibility and includes capability, seccomp and Landlock controls.
The rootless launchers run under the Android application UID. The APK builds
Termux PRoot as a separate executable. Walden's experimental ARM64 ELF loader
and syscall translator live in `app/src/main/cpp/rootless`. Sessions expose
selected character devices. The runners do not bind Android block devices or
verified partitions into the guest.

## Third-party sources

The build script pins and checksums external native inputs. These inputs
and the packages fetched by users keep their upstream terms. The
original Walden source uses [GPL-2.0-or-later](../LICENSE).

Distribute the APK that combines Walden with Apache-2.0 libraries under
the [GPLv3 terms bundled in the APK](../app/src/main/assets/licenses/GPL-3.0.txt)
and provide the corresponding source and build scripts. Third-party
component notices retain their own terms.
[FSF license compatibility](https://www.gnu.org/licenses/license-list.html#apache2)

- [Termux PRoot 5.1.107.102](https://github.com/termux/proot/tree/v5.1.107.102)
  is licensed under GPL-2.0-or-later. The APK includes its license and a
  `termux-proot-source.tar` asset with the original source, Walden's
  patch and build script, and the source archives for talloc and
  libandroid-shmem.
- Wayland 1.26.0 and libffi 3.8.0 build from their upstream source releases.
  The build also generates C protocol bindings from the host's
  wayland-protocols XML. [Wayland](https://wayland.freedesktop.org/releases.html),
  [libffi](https://github.com/libffi/libffi/releases/tag/v3.8.0),
  [Wayland Protocols](https://gitlab.freedesktop.org/wayland/wayland-protocols)
- [libvterm](https://www.leonerd.org.uk/code/libvterm/),
  [dbus-fast](https://github.com/Bluetooth-Devices/dbus-fast) and
  [msgpack-python](https://github.com/msgpack/msgpack-python).
  Their notices are included in the APK's assets.
- [Shizuku's service icon](https://github.com/RikkaApps/Shizuku/blob/2650830c/manager/src/main/res/mipmap-xxhdpi/ic_launcher.png)
  identifies the Android service in the device settings.


## Legacy graphics protocol

The Wayland host is implemented in Walden. Its optional AHB route retains
the wire name `piperella_dmabuf_acquire_v1`, the socket name
`piperella-wayland-0`, and the environment variable `PIPERELLA_AHB_SOCKET`
for legacy custom Mesa deployments. The preset importer also recognizes
the old value `piperella-ahb`. These strings are compatibility identifiers.

## Rootless syscall checks

Run `tests/runtime/fhs.sh` in a temporary Linux guest. It checks standard
paths, descriptors, hard links, FIFOs, process visibility and the
distribution's package database.

Build `tests/runtime/guest-syscalls.c` with the Android ARM64 NDK clang
using `-ffreestanding -nostdlib -fno-stack-protector -Wl,--no-dynamic-linker -pie`.
Place the executable in a temporary guest's `/tmp` and run it through
Walden's rootless launcher. The test exits with a nonzero status on the
first failure. It exercises anonymous file publication, Unix socket
names and peer credentials, and the three System V IPC object types.
