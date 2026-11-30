# Linux compatibility

Walden uses Termux's PRoot executable for the rootless runtime. It supplies
its own PTY, mount list, environment and rootfs metadata. The Termux home
directory and tool prefix are outside the guest. Use the distribution's
own package manager and binaries inside the guest.

## Runtime boundaries

| Area | PRoot | Chroot |
| --- | --- | --- |
| Authorization | Android application UID. The administrator shell uses a virtual Linux UID 0. | Android root creates the mount namespace. The running shell receives the selected Linux account or the restricted maintenance identity. |
| Processes | Android controls what the app can inspect. Walden exposes a limited set of proc files and optional Shizuku snapshots. | The runner serves a per-session proc view when the kernel permits it. A device without the required proc support receives a reduced metadata view. |
| Storage | An app-managed rootfs, selected Android character devices and guest `/dev/shm`. | The shared managed rootfs or an explicitly linked external directory, plus a private `/dev` with character-device allowlisting. |
| System services | Start any services required by the distro or preset explicitly. | Start any services required by the distro or preset explicitly. |
| Graphics | SHM works without device access. GPU acceleration depends on the Android UID's access to the GPU character device and the installed graphics stack. | The runner can bind compatible GPU character devices for a session. The installed driver and supported buffer protocols still determine acceleration. |

`ps`, full `df` output, monitoring tools, namespace sandboxes and hardware
acceleration depend on interfaces supplied by the runtime or kernel. A check
mark in the readiness dialog means that the reported checks passed for that
container. For current graphics coverage, see the [test history](release-audit.md).
The [Fedora notes](fedora-rootfs-compatibility.md) describe settings left over
from the earlier externally managed desktop.

## Tablet checks

The December 1, 2026 checks used ARM64 base images from the distro projects
and an isolated Termux PRoot-Distro 5.10.3 session for comparison. Each
Walden distro used a temporary rootfs. The Chroot checks invoked the
app's native runner under existing device authorization.

| Check | Results on the tablet |
| --- | --- |
| Shell, FHS directories and PTY | Alpine 3.24.4, Fedora 45 and Ubuntu 26.04.1 started in PRoot and Chroot. The terminal file descriptor passed `test -t 0` in both modes. Chroot's separate devpts still leaves `tty` unable to name the inherited PTY on these images. |
| Disk and shared memory | `df -h`, `df -h /` and `/dev/shm` passed in all three images from the app's PRoot terminal after adding the virtual mount table. The table lists the rootfs and session shared memory. Chroot reported its own mounts. |
| Package tools | `apk`, `dnf` and `apt` reported their versions. BusyBox, Bash and Dash queries passed through their respective package databases. This run did not exercise upgrades. |
| Process visibility | Chroot Alpine and Ubuntu listed a child started in the same session and hid Android PID 1. The Fedora base image did not include `ps`. The Walden PRoot test did not see the Alpine child, and Ubuntu's `ps` required more procfs entries. Termux's isolated Alpine session could see its child. |
| Hard links and `/proc/self/exe` | The Chroot runner passed both checks. Android denied ordinary PRoot hard links and the limited proc view could not resolve `/proc/self/exe`. Termux enables link-to-symlink emulation by default. Walden uses it for PRoot-only presets so a rootfs that can also start in Chroot keeps its native link semantics. |
| Local archive DNS | A fresh Ubuntu import used the Android network's DNS settings and resolved `example.org` from the app terminal. Existing nonempty resolver files in the archive take precedence. |
| Wayland direction keys | A test Wayland client received the press and release for Up, Down, Left and Right from Android key injection and a virtual hardware keyboard. Firmware shortcuts and individual IMEs can intercept keys at other stages. |

GNU `id` on the Ubuntu base image reported an unnamed supplemental Android
group. Chroot retains GID 3003 for network access. The PRoot process uses the
app's Android groups. Chroot now exposes `/dev/fd` and the standard-stream
links through its private proc view. That view exposes descriptor paths
but cannot reproduce all procfs operations, such as reopening an anonymous
pipe by pathname.
