# Linux compatibility

Walden has two ARM64 runtimes. The rootless mode uses Walden's own ELF
loader and system call translator. The app still stores this mode as
`PRoot` for compatibility with existing settings. Chroot starts under
Android root, enters a private mount namespace, detaches the old root
and drops privileges before running the client.

| Area | Rootless | Chroot |
| --- | --- | --- |
| Root filesystem | Runs the distribution's executables against an app-managed image. The guest resolves absolute and relative paths inside that root. | Uses the same managed image or an external path linked through the app. |
| Devices and storage | Provides a private device directory, selected character devices, standard streams, shared memory and a virtual mount table. | Mounts a private device directory and selected character devices. The mount table describes the actual namespace. |
| Process view | Lists the session's processes. Projects the guest identity, executable, command line, ELF auxiliary vector and file descriptors. | Provides a scoped proc view when the device supports it. A reduced proc view supplies system metadata on other devices. |
| Identity | The launcher uses the Android app UID. Linux UID, GID and supplementary group changes are virtual. | The shell runs as the selected account or the restricted maintenance identity. |
| System V IPC | Shared memory, semaphore arrays and message queues use session-private implementations. | Availability follows the Android kernel and the runner's restrictions. |
| Networking | Uses Android's network access and the distro's resolver configuration. | Uses the Android host network with the guest resolver configuration. |

Android mounts and Termux tools are outside the guest filesystem. Shizuku
can supply host statistics when Android restricts the corresponding proc
files. Without it, the rootless proc view supplies boot metadata and
process information. Its fallback CPU fields contain no host load data.

## Files that survive a mode switch

Walden attempts a native hard link first. On Android filesystems that
deny it, the names point to one backing inode inside the rootfs. The
rootless runtime projects the file type and reference count, and Chroot
can read and modify the same bytes. Chroot can see those aliases as
symlinks when it inspects them without following links. Zero-reference
backing files remain in the image so changes made outside the rootless
runtime cannot cause data loss.

The archive importer uses the same backing store for hard links. Older
PRoot presets with a `.l2s` backing directory can still read their original
files in rootless mode. A reset installs a fresh copy with portable links.

## Tablet checks

The checks use temporary Alpine 3.24.4, Fedora 45 and Ubuntu 26.04.1
ARM64 images in an ARM64 Android test environment. Termux PRoot-Distro 5.10.3 in
isolated mode provided the comparison. [PRoot-Distro reference](https://github.com/termux/proot-distro/blob/master/README.md)

- The rootless runtime runs the three shells, FHS paths, `df`,
  package database queries and hard links. Alpine and Ubuntu can list
  a child started inside the same session. The Fedora base image omits
  `ps`.
- Ubuntu's Rust coreutils starts through its hard-linked executable names.
  The app installed `tree` from the Alpine and Ubuntu repositories.
  Alpine's database update exercises the anonymous temporary file and
  link path. Fedora's `test -t`, `stty` and session D-Bus passed on the
  tablet. The system D-Bus bridge separately registered NetworkManager,
  BlueZ and UPower using a MessagePack fixture.
- The native syscall fixture checks shared memory across a fork,
  blocking message and semaphore operations, semaphore timeouts, writes
  after promoting an anonymous file, and Unix socket names and peer
  credentials.
- An Android app session delivered press and release events for all four
  arrow keys to a rootless Wayland client. The full Fedora Niri preset
  download stalled during the optional smoke test. The [graphics test history](release-audit.md)
  covers earlier desktop performance measurements.

Chroot's scoped proc view can list and resolve descriptors but cannot
always reopen anonymous pipes by pathname. Terminal device naming also
depends on access to the session's devpts. Namespace-dependent services
and tools that require kernel privileges can behave differently from a
full Linux boot. The app currently launches native ARM64 images.
CPU architecture emulation and nested ptrace are unavailable.
