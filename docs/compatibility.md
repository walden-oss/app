# Linux compatibility

Walden's default rootless backend is Termux PRoot 5.1.107.102. It runs
under Walden's Android app UID and gives the Linux administrator shell
an emulated UID 0. **Experimental** runs Walden's independent ARM64
ELF loader and syscall translator. **Chroot** creates a private mount
namespace using authorized Android root and drops privileges before
starting the guest.

| Area | Built-in PRoot | Experimental | Chroot |
| --- | --- | --- | --- |
| Root filesystem | Runs the distribution's ARM64 executables and reuses the managed rootfs. | Uses the same managed rootfs. | Uses the same managed rootfs or a linked external path. |
| Devices | Selected character devices, standard streams and per-container shared memory. | Selected character devices and a synthetic proc view. | A private device directory and the actual namespace mount table. |
| Processes | The session's PIDs, guest identity, command lines, executables, auxiliary vectors and descriptors. | An emulated, session-scoped proc view. | A scoped proc view where the device supports it. |
| System V IPC | Shared memory, message queues and semaphore arrays from Termux PRoot. | Walden's independent System V IPC implementation. | Availability follows the Android kernel and the runner's restrictions. |
| Networking | Android network access with the distribution's DNS configuration. Linux session settings can redirect privileged service ports. | Android network access with the distribution's DNS configuration. | Android network access with the guest resolver. |

Without Shizuku, Android may block host CPU statistics. The built-in
PRoot backend supplies boot metadata and counters with zero values in
that case. The system-status bridge can report real counters when the
Android permission is available.

## Switching a root filesystem

Walden's archive importer keeps real hard links when Android allows
them. On devices that reject the link, the importer and PRoot use
guest-relative aliases to one backing inode in the rootfs. All three
runtimes can read and modify its contents. In Chroot, tools that inspect
an alias without following symlinks can still see it as a symlink.
Older Walden aliases remain readable. Images with an old Termux
`.l2s` store may contain absolute host paths and still require PRoot.
A reset from the original archive installs a fresh image with portable
aliases.

## Alternate PRoot binaries

The update screen verifies the Termux repository's OpenPGP signature
and SHA-256 digests before installing a package. The executable and
bundled loader must successfully start a guest test before the version
becomes selectable. An imported raw binary may bring its own
compatibility behavior. Walden's PID filtering, virtual group handling
and anonymous-file publication fixes are in the built-in binary. The
Termux package and custom binaries use Walden's portable-link adapter
when their PRoot implementation uses the standard link format.
[Termux PRoot](https://github.com/termux/proot/tree/v5.1.107.102),
[Termux ARM64 package index](https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/)

## Tablet checks

The comparison uses Termux PRoot-Distro 5.10.3 in isolated mode and
native ARM64 images for Alpine 3.24.4, Fedora 45 and Ubuntu 26.04.1. The
shell smoke test covers FHS paths, descriptors, pipes, hard links, FIFOs,
process tools and package database queries. The native regression fixture
covers System V IPC, socket credentials and writes through an anonymous
file descriptor after publication. Fedora's RPM transaction installs
`xkeyboard-config`, `kbd`, `systemd` and the Niri dependencies without
the previously reported hard-link errors. The app also installs its Niri preset
from a clean Fedora image, validates the configuration and opens Foot
inside the resulting Wayland session.
[PRoot-Distro reference](https://github.com/termux/proot-distro/blob/master/README.md)

Walden does not bind Termux tools, Android block devices or verified
system partitions into guest sessions. Chroot's proc view cannot always
reopen anonymous pipes by pathname. Several namespace-dependent services
need kernel privileges unavailable to a rootless session.

The built-in PRoot uses an imported static QEMU binary for foreign
architectures. It launches the emulator with the APK loader and omits
PRoot's host-root bind. The tablet runs Alpine shells for x86-64, i686,
ARMv7 and RISC-V 64. The x86-64 session also runs the FHS script and
`apk add tree` in the app. A native Ubuntu session traces `/bin/true`
with `strace`.
