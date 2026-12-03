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

Walden runs Linux terminals and Wayland apps on Android.

> Named after Thoreau's *Walden*. I built it to run Linux tools for class on an Android tablet and leave my gaming laptop at home.

## Features

- **Containers and presets**
  - SHA-256-verified distro downloads, tar import and linked rootfs
  - Termux PRoot and Hybrid mode
  - Chroot and experimental rootless runtime (ARM64)
  - PRoot binary updates and imports, QEMU user mode
  - Declarative presets and visual launch editor
  - Community catalog and portable configuration bundles
  - Install progress, recovery and container reset
  - Optional runtime package installation
  - Per-container settings, user and administrator shells
- **Wayland display**
  - Searchable Linux app picker with grid, list and pinned Android shortcuts
  - Desktop sessions and direct app windows in Android freeform or split screen
  - Window-matched resolution, render scaling and per-container interface density. [Scale detection](docs/display-scale.md)
  - Live startup logs and first-frame status
  - Fit, Fill and 1:1 presentation
  - Refresh target, frame cap and buffer controls
  - Immersive fullscreen, picture-in-picture and cutout avoidance
  - FPS, 1% low and frame history overlay with adjustable position, opacity and blur
- **Graphics and drivers**
  - PanVK and Turnip catalogs with GPU, ABI and distro matching
  - Release history, driver imports and Android package export
  - Read-only session driver injection and Vulkan loader fallback
  - Chroot GPU and DMA heap allowlists
  - Damage-aware SHM, direct AHB and Vulkan DMA-BUF import
  - Android FrameTimeline, Mesa FIFO pacing and SIMD SHM copies
- **Keyboard and touch**
  - ANSI 104-key remapping, hardware key detection and accessibility forwarding
  - Direct touch, simulated touchscreen and trackpad
  - Pointer capture, stylus and Android IME
  - Configurable Back and double-Back
  - Floating sidebar and shortcut bar, edge snapping and position memory
  - Custom desktop controls icon
  - Live orientation, touch mode and media controls
- **Terminal**
  - 256-color PTY, pinch zoom and TUI mouse input
  - Fullscreen and display cutout avoidance
  - Android Canvas and OpenGL ES renderers
  - Kitty keyboard and graphics protocols
  - Styled and colored underlines
  - OSC 8 hyperlinks, OSC 52 clipboard, OSC background and progress
  - Editable tap and hold shortcuts, optional wrapping and hardware-keyboard hiding
  - Shared or separate terminal and desktop shortcuts
- **Appearance**
  - Material 3 Expressive and Monet palettes
  - Animated navigation, adaptive settings and predictive Back
  - Custom ANSI palettes and online iTerm2 schemes
  - Nerd Font downloads and ordered fallback fonts for CJK
- **Android bridges**
  - Plain-text clipboard sync
  - Android audio routes, microphone and camera
  - USB authorization and descriptor forwarding
  - Read-only NetworkManager, BlueZ and UPower on private System D-Bus
  - Shizuku-assisted CPU statistics in PRoot
- **Diagnostics and updates**
  - Workbench readiness checks and failure details
  - ANSI session log history and export
  - SHM, AHB, EGL and Vulkan probes with JSON profiles
  - About page, launch-time update check, release notes and APK downloads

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

1. On Android 14 or later, install the universal APK or the APK for your device's ABI. [Latest release](https://github.com/walden-oss/app/releases/latest)
2. In **Containers**, choose **Download a distribution** for a shell or **Browse configurations → Fedora 45 (Niri)** for a desktop on ARM64.
3. Select the container and return to the workbench. Tap **Open terminal** or **Niri**.

## Development and docs

Build on Linux with `gradle :app:assembleDebug`. [Development guide](docs/development.md)

- [Containers and first run](docs/containers.md)
- [Writing a preset](docs/presets.md)
- [Display, graphics and input](docs/display-and-input.md)
- [Device bridges](docs/device-bridges.md)
- [Compatibility](docs/compatibility.md)
- [Device test history](docs/release-audit.md)

## Credits

- Default rootless backend from [Termux PRoot](https://github.com/termux/proot)
- Runtime and display references from [PRoot-Distro](https://github.com/termux/proot-distro), [Termux:X11](https://github.com/termux/termux-x11) and [Piperella](https://github.com/Piperella/Piperella-Wayland-Compositor)
- Driver builds from [LFDev's Mesa for Android Container](https://github.com/lfdevs/mesa-for-android-container)
- Terminal, Android services and banner from [libvterm](https://www.leonerd.org.uk/code/libvterm/), [Shizuku](https://github.com/RikkaApps/Shizuku) and [Socialify](https://socialify.dev/)

## License

Walden source uses the [GPL-2.0-or-later](LICENSE). Dependencies and drivers retain their upstream licenses. [Third-party sources](docs/development.md#third-party-sources)
