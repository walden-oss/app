# Container configuration

Open a container’s settings, select **Linux session**, then open
**Container configuration**. The Launch tab previews the workspace buttons.
Add a terminal or Wayland action, set a primary action, and drag actions to
reorder them. The two shell buttons can be enabled independently. A saved
action is used the next time it starts.

Managed containers can also have an installation recipe. It runs during
creation or reset. You can edit the recipe and launch actions separately.
An existing or linked rootfs can register a Wayland action that points to
its own compositor executable and configuration.

## Templates and fields

The bundled [index](../app/src/main/assets/presets/index.json) contains a
Fedora 45 template with Niri. Walden reads the template index from the APK.
The index and each template use schema version 1. A template can declare a
`configuration` object with `schema: 1`, a `launch` object and an
`install` recipe. Walden also accepts the original flat template fields.

| Recipe field | Purpose |
| --- | --- |
| `rootfs` | Image source, version, architecture (`aarch64`), HTTPS URL, byte count and SHA-256. Use `redirectHosts` for permitted redirects. An existing container can use its original archive. |
| `prepare` | Commands before package installation. |
| `packageInstall`, `packages` | Package command and package names to append to its arguments. |
| `files` | Absolute guest `path` and either inline `text` or a bundled `asset` under `presets/files/`. Set `replace: true` to replace an existing file. |
| `setup`, `verify`, `cleanup` | Initialization, checks and cleanup commands, in that order. A failed command stops installation. |

Commands use an `argv` array with an absolute executable path.
`workingDirectory` defaults to `/`. Optional variables go in
`environment`. To run a script, place it with `files` and call it with
`/bin/sh` in `setup`.

The `launch` object holds ordered `actions`, an optional `primaryId`,
`showUserShell` and `showAdminShell`. Each action has an `id`, `label`,
`kind` (`terminal` or `wayland`) and command fields. A Wayland action can
request a session bus with `dbusSession`, which defaults to `true`.
`requiresFiles` lists paths for the readiness check.

A desktop shell such as Noctalia can be installed by the recipe and
started from a compositor’s configuration. Walden controls the display
socket, injected drivers and device bridges from the app’s settings.

## Runtime and recovery

The runtime selected at creation is saved with the container. A fixed
Chroot, PRoot or experimental selection is also used for provisioning.
Hybrid provisions with PRoot and can start a session through Chroot when
root has been authorized.

The installer shows the phase above a read-only terminal. Programs can
use ANSI colors and OSC 9;4 progress. Continuing reuses a verified
download when available, then unpacks a fresh staging directory before
it runs the recipe again. Walden registers the replacement only after
the complete recipe succeeds.
