# Container configuration

Open a container’s settings, select **Linux session**, then open
**Container configuration**. The Launch tab previews the workspace buttons.
Use **+ → App launcher** to add the application picker to this container.
**Custom command** opens the terminal or Wayland command editor. Tap an
action to rename it, open its menu to make it primary, or drag to reorder.
The two shell buttons can be enabled independently. A saved action is used
the next time it starts.

Managed containers can also have an installation recipe. It runs during
creation or reset. You can edit the recipe and launch actions separately.
An existing or linked rootfs can register a Wayland action that points to
its own compositor executable and configuration.

## Community configurations and bundles

Open **Containers → Browse configurations → Community** to browse
[Walden Catalog](https://github.com/walden-oss/catalog). A catalog entry
pins the commit and checksums for its manifest and assets.

Open **Containers → Import configuration bundle** to load a
`.waldenbundle` file. The ZIP holds `config.json` at its root and the
files referenced under `assets/`. Pick a local rootfs archive or download
the pinned image. If the manifest declares an image, a local archive must
match its SHA-256. Walden shows the launch commands, install steps and
file destinations before installation.

Community configurations and bundles use the
[version 2 schema](https://github.com/walden-oss/catalog/blob/main/schema/container-config/v2.schema.json).
Their top-level fields include `schema: 2`, `id`, `name`, `version`,
`launch` and an optional `install` recipe. This entry copies an asset
relative to the manifest into an absolute guest path.

```json
{
  "path": "/etc/niri/config.kdl",
  "asset": "assets/niri/config.kdl",
  "replace": true
}
```

Walden saves the verified configuration and its assets alongside the
installation metadata. Reset and resume reuse those bytes.
The bundled [index](../app/src/main/assets/presets/index.json) and
existing version 1 configurations retain their APK-relative asset paths.

## Recipe fields

| Recipe field | Purpose |
| --- | --- |
| `rootfs` | Image source, version, architecture, HTTPS URL, byte count and SHA-256. Use `redirectHosts` for permitted redirects. A local bundle can omit this block and prompt for an archive. |
| `prepare` | Commands before package installation. |
| `packageInstall`, `packages` | Package command and package names to append to its arguments. |
| `files` | Absolute guest `path` and either inline `text` or `asset`. Set `replace: true` to replace an existing file. |
| `setup`, `verify`, `cleanup` | Initialization, checks and cleanup commands, in that order. A failed command stops installation. |

Commands use an `argv` array with an absolute executable path.
`workingDirectory` defaults to `/`. Optional variables go in
`environment`. To run a script, place it with `files` and call it with
`/bin/sh` in `setup`.

The `launch` object holds ordered `actions`, an optional `primaryId`,
`showUserShell` and `showAdminShell`. Each action has an `id`, `label` and `kind`.
The `terminal` and `wayland` kinds take command fields. A Wayland action can
request a session bus with `dbusSession`, which defaults to `true`.
`requiresFiles` lists paths for the readiness check.

A `launcher` action opens the native application picker. The container
editor generates its ID automatically. For a local configuration bundle,
choose an ID and add the entry to `launch.actions`. As of Walden 0.6.0,
the community catalog's v2 validator accepts only terminal and Wayland actions.

```json
{ "id": "my-apps", "label": "Applications", "kind": "launcher" }
```

The picker reads the guest user's XDG application directories and icon
themes. User entries override system entries with the same desktop-file ID.
It honors desktop-entry visibility, desktop names and executable checks.
It expands field codes as individual arguments. Entries with `Terminal=true`
run in the workspace terminal with their declared working directory. Linked Chroot
containers use their configured guest account to read the tree.

Type an app name, desktop ID or keyword. The arrow keys select a result,
Enter opens it and Escape closes the picker. The layout buttons switch
between a segmented list, two columns and a grid. Pinch the grid to choose
from three to seven columns. Walden remembers the view and grid density.
Long-press an app to launch it with MangoHud when the guest provides the
executable. Graphical apps can also be pinned on supported Android launchers. A shortcut resolves its container,
action and desktop entry again when opened.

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
