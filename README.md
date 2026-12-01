<p align="center">
  <img src="https://socialify.dev/walden-oss/app/image?name=0&amp;owner=0&amp;language=1&amp;custom_language=Kotlin&amp;description=1&amp;custom_description=Walden&amp;font=Inter&amp;pattern=Overlapping%20Hexagons&amp;theme=Auto&amp;logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxMDggMTA4Ij48cmVjdCB3aWR0aD0iMTA4IiBoZWlnaHQ9IjEwOCIgcng9IjI1IiBmaWxsPSIjMTkyMDM5Ii8%2BPHBhdGggZD0iTTI1IDQzVjMyYzAtNSA0LTkgOS05aDI3YTkgOSAwIDAgMSA5IDl2NGgtN3YtNGEyIDIgMCAwIDAtMi0ySDM0YTIgMiAwIDAgMC0yIDJ2MTFaIiBmaWxsPSIjNzdkOGM4Ii8%2BPHBhdGggZmlsbD0iI2M1ZDFmZiIgZmlsbC1ydWxlPSJldmVub2RkIiBkPSJNNDIgMzhoMzRhOCA4IDAgMCAxIDggOHYyOWE4IDggMCAwIDEtOCA4SDQyYTggOCAwIDAgMS04LThWNDZhOCA4IDAgMCAxIDgtOFptMCA3Yy0uNiAwLTEgLjQtMSAxdjI5YzAgLjYuNCAxIDEgMWgzNGMuNiAwIDEtLjQgMS0xVjQ2YzAtLjYtLjQtMS0xLTFaIi8%2BPHBhdGggZD0ibTQ4IDU1IDQtNCAxMCA5LTEwIDktNC00IDYtNVptMTYgOWg4djVoLThaIiBmaWxsPSIjZWZmM2ZmIi8%2BPC9zdmc%2B" alt="Walden and Kotlin" width="820">
</p>

<p align="center">English · <a href="README_zh.md">简体中文</a></p>

<p align="center">
  <a href=".github/workflows/dev.yml"><img src="https://img.shields.io/badge/CI-Android%20build-5856D6?style=for-the-badge" alt="Build workflow"></a>
  <img src="https://img.shields.io/badge/Android-14%2B-3DDC84?style=for-the-badge&amp;logo=android&amp;logoColor=white" alt="Android 14 and newer">
  <img src="https://img.shields.io/badge/ABI-4%20targets-5865F2?style=for-the-badge" alt="ARM64, ARMv7, x86 and x86-64">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--2.0--or--later-blue?style=for-the-badge" alt="GPL-2.0-or-later"></a>
</p>

Walden runs Linux terminals and Wayland apps on Android. You can start with a
minimal root filesystem, use a desktop preset, or link an existing chroot.

> Named after Thoreau's *Walden*. The project began as a way to run
> Linux coursework tools on an Android tablet.

## Features

- Run managed Linux root filesystems with rootless PRoot or an authorized
  Chroot on ARM64. Download a native image, import a tarball, or link an
  existing chroot.
- Install a desktop from a declarative preset. A preset can install packages,
  place files inside the container and add its own launch buttons.
- Run a Wayland desktop or a single app with configurable display size,
  orientation, refresh rate, touch gestures and hardware key mapping.
- Use an interactive 256-color terminal, optional Android device bridges and
  a separate diagnostics page for display and driver experiments.

## Quickstart

1. Download a debug APK from a successful **Dev** run in the repository’s Actions tab
   or [build it locally](docs/development.md). Choose the APK for your
   device or use the universal APK. Walden requires Android 14 or later.
2. On ARM64, use **Containers → Guest preset → Fedora 45 · Niri** to install
   a desktop. Use **Download a distribution** to start with a native shell.
3. Select the container and return to **Workspace**. Use the preset's **Niri**
   button for the desktop, or **Open terminal** for a shell. Tap the readiness
   badge to see what was checked.

## Development and docs

Build with `gradle :app:assembleDebug` on a Linux host with the Android SDK
and NDK. The [development guide](docs/development.md) lists the pinned versions
and explains where to work on the runtime, Wayland host and Android bridges.

| Guide | Covers |
| --- | --- |
| [Containers and first run](docs/containers.md) | Importing, linking, runtime selection, reset and removal |
| [Writing a preset](docs/presets.md) | Manifest fields, launch actions and installation recovery |
| [Display, graphics and input](docs/display-and-input.md) | Wayland, Mesa, keyboard mapping and render measurements |
| [Device bridges](docs/device-bridges.md) | Audio, camera, USB, clipboard and Android status |
| [Compatibility](docs/compatibility.md) | Verified commands, runtime capabilities and device constraints |
| [Test history](docs/release-audit.md) | Earlier device measurements and integration checks |

## Credits

- [Termux:X11](https://github.com/termux/termux-x11) for input handling and
  Android display ideas.
- The default rootless backend comes from [Termux PRoot](https://github.com/termux/proot).
  [PRoot-Distro](https://github.com/termux/proot-distro) is the reference for
  the Linux session environment.
- [LFDev's Mesa for Android Container](https://github.com/lfdevs/mesa-for-android-container)
  for Mesa builds that Walden's driver manager can install.
- [Piperella](https://github.com/Piperella/Piperella-Wayland-Compositor) for
  early Wayland architecture research.
- [Shizuku](https://github.com/RikkaApps/Shizuku) for optional Android service
  access and its service icon. [libvterm](https://www.leonerd.org.uk/code/libvterm/)
  provides terminal emulation. [Socialify](https://socialify.dev/) generated the header.

## License

Walden's source code is available under the [GPL-2.0-or-later](LICENSE). Bundled
dependencies and downloadable driver builds retain their upstream licenses.
See [third-party sources](docs/development.md#third-party-sources).
