# Writing a desktop preset

The bundled [index](../app/src/main/assets/presets/index.json) declares
Fedora 45 with Niri. The index and each preset use schema version 1. Walden
reads the index from the APK. A preset installs inside a staged rootfs
using PRoot compatibility for hard links.

| Field | Purpose |
| --- | --- |
| `rootfs` | Image source, version, architecture (`aarch64`), HTTPS URL, byte count and SHA-256. Add permitted redirect hosts in `redirectHosts`. |
| `prepare` | Commands that run before package installation. |
| `packageInstall`, `packages` | Walden appends the package names to the installation command in the listed order. |
| `files` | Writes inline `text` or an APK `asset` below `presets/files/` to an absolute path in the rootfs. Replacing an existing file requires `replace: true`. |
| `setup`, `verify`, `cleanup` | Runs initialization, checks and cleanup in that order. A failed command stops the installation. |
| `primaryAction`, `actions` | Registers one main button and additional buttons on the workspace. |
| `showUserShell`, `showAdminShell` | Control the two shell buttons. Both default to `true`. |

Commands use an `argv` array. The executable and optional `workingDirectory`
are absolute Linux paths. The default directory is `/`. Add variables in the
optional `environment` object. A shell script can be placed with `files` and
called through `/bin/sh` in `setup`.

## Launch actions

A launch action has an `id`, a visible `label`, a `kind` and command fields.
A `terminal` action runs in the built-in terminal. A `wayland` action connects
to Walden's compositor and can request its own session bus with
`dbusSession`. It defaults to `true`. Declare necessary files in
`requiresFiles` so the readiness dialog can check for them.

The installed container's desktop settings display its declared Wayland
actions. Niri executable, KDL and Noctalia fallback settings apply to
containers without presets. For a preset that starts Noctalia, install
it through the preset and use a compositor startup rule in a `files` asset.
Desktop environment overrides still apply to preset Wayland actions. Walden
sets the Wayland socket and runtime directory itself and controls driver
variables for injected drivers and software fallback.

## Pausing and recovery

The installer shows the current step above a read-only terminal. Programs
can send ANSI color and OSC 9;4 progress to the terminal. Failure output
stays visible and can be reopened after app restart. A supported mirror can
resume a partial transfer. The archive is always checked before extraction.

Continuing uses any verified archive already on disk and unpacks a clean
staging directory before running the preset again. This keeps interrupted
package transactions out of the replacement rootfs. A completed installation
is registered atomically.
