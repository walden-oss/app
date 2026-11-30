# Development

Build on a Linux host with JDK 17, Gradle 9.4.1, Android SDK platform
`android-37.0`, build tools 36.0.0 and NDK 29.0.14206865. The APK targets
ARM64. The following commands install the Debian or Ubuntu host dependencies and build the APK.

```sh
sudo apt-get install curl dpkg-dev patchelf patch libwayland-bin wayland-protocols libxkbcommon0 xkb-data python3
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
Do not add raw block devices or Android system partitions to the guest
mounts. PRoot runs under the Android application UID and uses a separate
packaged executable.

## Third-party sources

The build script pins and checksums external native inputs. These inputs
and the packages fetched by users keep their upstream terms. The
original Walden source uses [GPL-2.0-or-later](../LICENSE).

Distribute the APK that combines Walden with Apache-2.0 libraries under
the [GPLv3 terms bundled in the APK](../app/src/main/assets/licenses/GPL-3.0.txt)
and provide the corresponding source and build scripts. Third-party
component notices retain their own terms.
[FSF license compatibility](https://www.gnu.org/licenses/license-list.html#apache2)

- [Termux PRoot v5.1.107.102](https://github.com/termux/proot/tree/v5.1.107.102)
  and its [Termux build recipe](https://github.com/termux/termux-packages/tree/master/packages/proot).
  Walden runs it as a separate executable.
- [Termux package recipes](https://github.com/termux/termux-packages/tree/master/packages)
  for libtalloc, libandroid-shmem, libwayland, libffi and libandroid-support.
  The [Wayland source](https://gitlab.freedesktop.org/wayland/wayland)
  and [protocol definitions](https://gitlab.freedesktop.org/wayland/wayland-protocols)
  come from freedesktop.org.
- [libvterm](https://www.leonerd.org.uk/code/libvterm/),
  [dbus-fast](https://github.com/Bluetooth-Devices/dbus-fast) and
  [msgpack-python](https://github.com/msgpack/msgpack-python).
  Their notices are included in the APK's assets.
- [Shizuku's service icon](https://github.com/RikkaApps/Shizuku/blob/2650830c/manager/src/main/res/mipmap-xxhdpi/ic_launcher.png)
  identifies the Android service in the device settings.
