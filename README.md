<p align="center">
  <img src="https://socialify.dev/walden-oss/app/image?name=0&amp;owner=0&amp;language=1&amp;custom_language=Kotlin&amp;description=1&amp;custom_description=Walden&amp;font=Inter&amp;pattern=Overlapping%20Hexagons&amp;theme=Auto&amp;logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxMDggMTA4Ij48cmVjdCB3aWR0aD0iMTA4IiBoZWlnaHQ9IjEwOCIgcng9IjI1IiBmaWxsPSIjMTkyMDM5Ii8%2BPHBhdGggZD0iTTI1IDQzVjMyYzAtNSA0LTkgOS05aDI3YTkgOSAwIDAgMSA5IDl2NGgtN3YtNGEyIDIgMCAwIDAtMi0ySDM0YTIgMiAwIDAgMC0yIDJ2MTFaIiBmaWxsPSIjNzdkOGM4Ii8%2BPHBhdGggZmlsbD0iI2M1ZDFmZiIgZmlsbC1ydWxlPSJldmVub2RkIiBkPSJNNDIgMzhoMzRhOCA4IDAgMCAxIDggOHYyOWE4IDggMCAwIDEtOCA4SDQyYTggOCAwIDAgMS04LThWNDZhOCA4IDAgMCAxIDgtOFptMCA3Yy0uNiAwLTEgLjQtMSAxdjI5YzAgLjYuNCAxIDEgMWgzNGMuNiAwIDEtLjQgMS0xVjQ2YzAtLjYtLjQtMS0xLTFaIi8%2BPHBhdGggZD0ibTQ4IDU1IDQtNCAxMCA5LTEwIDktNC00IDYtNVptMTYgOWg4djVoLThaIiBmaWxsPSIjZWZmM2ZmIi8%2BPC9zdmc%2B" alt="Walden and Kotlin" width="820">
</p>

<p align="center">English &nbsp; <a href="README_zh.md">简体中文</a></p>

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

### Containers and presets

- Download a SHA-256-verified rootfs for Fedora, Alpine, Ubuntu, Debian and
  other distributions, import a local tarball, or link an existing chroot.
- Run with rootless Termux PRoot or authorized Chroot on ARM64. Compatible managed
  root filesystems can use either runtime. Set per-container overrides, open separate
  user and administrator shells, and switch between the built-in and an updated
  PRoot binary.
- Use a preset to install packages, write configuration files, and add terminal or
  Wayland launch buttons to the workspace. Edit actions in the app, inspect failed
  readiness checks, and reset a managed container from its recipe.

### Wayland and GPU drivers

- Run a full Wayland desktop such as Niri, or launch a single Wayland app directly
  on an Android surface. Adjust guest resolution, orientation, refresh target,
  frame cap and buffer settings.
- Use shared-memory output or pass the same Android Hardware Buffer from a
  compatible PanVK build to the Android surface. Match Mesa releases to the
  container's distribution and ABI, import a driver archive, or use the
  container's existing driver.
- Use the Debug page to compare SHM, AHB, EGL and Vulkan paths. Inspect frame
  timings and buffer counts, and export probe profiles as JSON.

### Keyboard, touch and text input

- Remap physical keys on a full ANSI 104-key layout with extra media and system
  keys. Press a key to select it, then change its output or ignore it. Optional
  accessibility forwarding can capture additional shortcuts that Android delivers.
- Switch between direct touch, simulated touchscreen and trackpad modes. Configure
  pointer capture, scroll direction, stylus behavior and Android Back. Compatible
  Wayland clients can compose text through the Android IME.

### Terminal and appearance

- Use the embedded 256-color PTY for interactive CLI and TUI apps. It supports
  mouse reporting, Kitty keyboard sequences, pinch-to-zoom and fullscreen.
  Programs can set the terminal background and report progress using OSC sequences.
  Review earlier session logs with their ANSI colors or export them.
- Follow the app's Monet palette, preview online iTerm2 schemes, or save custom
  palettes with 16 editable ANSI colors, a background and a cursor color.
  Download Nerd Fonts and order custom font fallbacks for CJK text and symbols.

### Android device bridges

- Sync plain-text clipboard contents while Walden is focused. Route sound through
  Android, use a microphone or camera, or pass an authorized USB descriptor to
  Linux software that accepts it.
- Expose Android Wi-Fi, Bluetooth and battery state through read-only
  NetworkManager, BlueZ and UPower interfaces on a private System D-Bus.
  Optional Shizuku access can provide CPU statistics to rootless PRoot.

### Screenshots

<table>
  <tr>
    <td width="50%"><a href="assets/screenshots/terminal-appearance.png"><img src="assets/screenshots/terminal-appearance.png" alt="Terminal appearance with a live ANSI palette and Nerd Font preview" width="420"></a><br>Terminal colors and fonts</td>
    <td width="50%"><a href="assets/screenshots/terminal-neovim.png"><img src="assets/screenshots/terminal-neovim.png" alt="Neovim running in the Fedora workspace terminal" width="420"></a><br>Neovim in Fedora</td>
  </tr>
  <tr>
    <td width="50%"><a href="assets/screenshots/keyboard-mapping.png"><img src="assets/screenshots/keyboard-mapping.png" alt="Physical keyboard mapping with Left Super selected" width="420"></a><br>Physical key mapping</td>
    <td width="50%"><a href="assets/screenshots/container-preset.png"><img src="assets/screenshots/container-preset.png" alt="Fedora and Niri preset preview with PRoot selected" width="420"></a><br>Fedora desktop preset</td>
  </tr>
</table>

## Quickstart

1. Download a debug APK from a successful **Dev** run in the repository’s Actions tab
   or [build it locally](docs/development.md). Choose the APK for your
   device or use the universal APK. Walden requires Android 14 or later.
2. On ARM64, use **Containers → Guest preset → Fedora 45 (Niri)** to install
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
