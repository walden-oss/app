# Containers and first run

Walden needs Android 14 or later. Chroot and the experimental launcher require ARM64.
If you still have the older development app installed,
its managed root filesystems and settings are in that app's Android storage.
Import an original archive or link your existing external chroot in Walden.
Android treats root, accessibility and Shizuku grants for Walden separately.

## Add a container

| Source | What Walden does |
| --- | --- |
| Download a distribution | Downloads a matching rootfs when the distribution publishes one, verifies its SHA-256 and installs the base system. |
| Browse configurations | Selects a built-in or community recipe with a pinned base image, packages and launch actions. |
| Import configuration bundle | Reads a portable `.waldenbundle` and installs it over a downloaded or local rootfs archive. |
| Import a local archive | Accepts root filesystems in tar, tar.gz, tar.xz or tar.bz2 format. |
| Link an existing rootfs | Registers an existing directory below `/data/local/` and a non-root account already in its `/etc/passwd`. Requires Chroot. |

The download catalog includes Fedora, Alpine, Ubuntu, Debian, Arch Linux ARM,
openSUSE, Void Linux, Devuan, AlmaLinux, Rocky Linux and CentOS Stream. Walden
uses the distribution's own archives for Fedora, Alpine, Ubuntu and Void. The
other entries use images published by Linux Containers.
[Linux Containers image catalog](https://images.linuxcontainers.org/)

Download and template dialogs save the chosen runtime with the container.
A minimal image starts from the built-in terminal. Add a desktop entry in
**Linux session → Container configuration** once its programs are installed.
Walden supplies DNS during import for images with an empty or
session-dependent resolver file.

## Run a session

- **Hybrid** uses PRoot until Walden has confirmed Chroot authorization. With
  that authorization, it can fall back to PRoot after a failed startup for
  a managed container that supports both modes.
- **PRoot** uses Termux PRoot under Walden's Android application UID.
  Its administrator shell uses an emulated Linux UID 0.
- **Experimental** uses Walden's ELF loader and syscall translator. You can
  switch to it in the container's Linux session settings.
- **Chroot** uses Android root to set up the namespace. The regular session
  drops capabilities and uses a non-root Linux identity. The separate
  administrator shell runs with six package-management capabilities and
  requires Landlock ABI 6. Linked containers are Chroot-only.

Settings are global by default. On a container row, swipe
toward the leading edge or tap the action menu to open container settings.
These overrides follow the container even after a reset.

**Settings → Linux session → PRoot binary** lets you check the Termux repository
for your ABI, install an update, or import a compatible executable or Debian
package. Tap the installed version to use it for subsequent PRoot sessions.
Walden keeps the built-in version available. Alternate builds must work with
the loader and libraries bundled in the APK.

**Settings → Linux session → QEMU user-mode** accepts a statically linked
Linux QEMU executable built for the device ABI. Import a rootfs archive
for the QEMU target. Walden detects it from the guest
shell and uses the built-in PRoot for the emulated session.

The workspace badge runs checks for the shell, PTY, shared memory and
configured launch actions. Open its dialog to inspect results or rerun checks.
The time until the first Wayland frame is tracked separately in the session log.

## Reset and removal

**Container settings → Linux session → Reset container** reconstructs a
managed container using its current installation recipe or original archive.
It builds a separate root filesystem and switches after the installation
succeeds. Older local imports may ask you to select the original archive again.

**Delete container** removes the managed root filesystem and its settings
after confirmation. You can open the action by swiping the row or from the
same Linux session settings. For an externally linked rootfs, the action is
**Unlink rootfs**. That removes the entry and its overrides. The external
root filesystem remains at its original path.

[Container configuration](presets.md) explains what happens after a paused or failed
installation.
