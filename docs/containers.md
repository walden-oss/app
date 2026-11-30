# Containers and first run

Walden needs Android 14 or later on an ARM64 device. If you still have the older development app installed,
its managed root filesystems and settings are in that app's Android storage.
Import an original archive or link your existing external chroot in Walden.
Android treats root, accessibility and Shizuku grants for Walden separately.

## Add a container

| Source | What Walden does |
| --- | --- |
| Download a distribution | Fetches an official Fedora, Alpine or Ubuntu ARM64 archive, checks its SHA-256 and installs the base system. |
| Client presets | Installs a pinned base image followed by the chosen preset's packages and files. |
| Import a local archive | Accepts root filesystems in tar, tar.gz, tar.xz or tar.bz2 format. |
| Link an existing rootfs | Registers an existing directory below `/data/local/` and a non-root account already in its `/etc/passwd`. Requires Chroot. |

A minimal image starts from the built-in terminal. During import, Walden supplies DNS for images with an empty or session-dependent resolver file. Install the Linux packages
you need inside that container. For Niri on Alpine, include `niri`, `dbus`,
`wayland-libs-server`, `mesa-egl` and `mesa-dri-gallium`. The bundled Niri
fallback also looks for a terminal such as `foot` and uses `fuzzel` as a launcher.

## Run a session

- **Auto** uses PRoot until Walden has confirmed Chroot authorization. With
  that authorization, it can fall back to PRoot after a failed startup for
  a managed container that supports both modes.
- **PRoot** uses Termux PRoot under Walden's Android application UID.
  Its administrator shell uses an emulated Linux UID 0. Walden provisions
  presets using this runtime.
- **Experimental** uses Walden's ELF loader and syscall translator. You can
  switch to it in the container's Linux session settings.
- **Chroot** uses Android root to set up the namespace. The regular session
  drops capabilities and uses a non-root Linux identity. The separate
  administrator shell runs with six package-management capabilities and
  requires Landlock ABI 6. Linked containers are Chroot-only.

Settings are global by default. On a container row, swipe
toward the leading edge or tap the action menu to open container settings.
These overrides follow the container even after a reset.

**Settings → Linux session → PRoot binary** lets you check the Termux ARM64
repository, install an update, or import a compatible executable or Debian
package. Tap the installed version to use it for subsequent PRoot sessions.
Walden keeps the built-in version available. Alternate builds must work with
the loader and libraries bundled in the APK.

**Settings → Linux session → QEMU user-mode** accepts a statically linked
ARM64 Linux QEMU executable for x86-64, i686, ARMv7, or RISC-V 64. Import
a rootfs archive for that architecture. Walden detects it from the guest
shell and uses the built-in PRoot for the emulated session.

The workspace badge runs checks for the shell, PTY, shared memory and
configured launch actions. Open its dialog to inspect results or rerun checks.
The time until the first Wayland frame is tracked separately in the session log.

## Reset and removal

**Container settings → Linux session → Reset container** reconstructs a
managed container from its original archive. Walden also reapplies the
original preset if there is one. It builds a new root filesystem in a
separate directory and switches after a successful installation. Older local
imports may ask you to select the original archive again.

**Delete container** removes the managed root filesystem and its settings
after confirmation. You can open the action by swiping the row or from the
same Linux session settings. For an externally linked rootfs, the action is
**Unlink rootfs**. That removes the entry and its overrides. The external
root filesystem remains at its original path.

[Writing a preset](presets.md) explains what happens after a paused or failed
installation.
