# Display, graphics and input

Walden provides a Wayland server and submits frames to an Android surface.
The basic transport is shared memory (SHM). A compatible PanVK WSI build can
render into an Android Hardware Buffer (AHB). The compositor imports and
submits the same buffer and returns it after consumption. Acquire fences
can be transferred on supported paths. The optional nested heap exposes
only the whitelisted `/dev/dma_heap/system` character device in Chroot.

Resolution choices preserve the native aspect ratio and show their pixel
dimensions. **Display behavior** has icon buttons for automatic rotation,
landscape and portrait. The preview and session use the same orientation.
Custom width and height are available alongside refresh mode, frame cap and
buffer settings.
The guest refresh rate describes the output the compositor reports. The
Android display mode determines what the physical screen can present.

The **Debug** page separates local Android rendering tests from guest
Wayland launches. Its probe profiles cover SurfaceControl, Android Vulkan
WSI, Vulkan AHB, EGL, software output and headless Wayland. They can be
imported and exported as JSON. Android `WorkspaceWayland` logs report SHM/AHB
submission counts and timing. Use Android presentation timestamps when
measuring displayed FPS.

The **Performance overlay** under **Display and rendering** has global
and per-container settings for its corner, opacity, background blur and
visible metrics. Select **FPS only** for a compact submission counter.
The 1% low uses the slowest submission intervals over the last five
seconds. Drag the preview or choose a corner in the button group to set its
position. The overlay follows the display cutout setting. Desktop controls
can enable the overlay, move it and switch to FPS only for the current
session. Background blur uses Android's window compositor when available.

## Mesa builds

Use **Settings → Linux session → Mesa driver file** to browse LFDev,
ZenithBlue, nihui or Banners releases. Walden uses the container's
`os-release` to match the GPU package against its distro and ABI. Archives
are checked against release metadata when size and digest are available.
Android Bionic packages can be downloaded for export. Linux Vulkan ICDs
can be injected into the selected runtime. Locally imported tarballs
are filtered for ARM64 driver content.

Chroot mounts compatible cached drivers read-only. PRoot stages a session
copy when the Android app can open the required GPU node. If PRoot cannot
access it, the session uses Mesa software rendering. The container still
provides the EGL vendor and Zink stack. Select its existing driver to use an
in-place Mesa or AHB configuration.

## Input

The **Keyboard mapping** editor has an ANSI 104-key layout and extra
system keys. Select an incoming key by pressing it or by selecting a keycap.
Assign an output, ignore the key, or restore the default mapping.
The Android accessibility service can intercept extra shortcuts while
Walden's window is in focus. Firmware can reserve global shortcuts before
Android offers them to the app.

Wayland receives evdev key codes. The four arrow keys go through the
surface's pre-IME path when it has focus. Text composition uses
`text-input-v3` on compatible clients. Android Back can send Backspace,
open the keyboard, or trigger another configured action. A quick double
Back leaves the desktop.

Pointer and trackpad modes support drag, two-finger horizontal and vertical
scroll, two-finger right click, three-finger middle click and a three-finger
down swipe for desktop controls. Drag the floating more-actions button to
snap it to a corner. Tap it for the Android keyboard, floating shortcuts,
performance overlay and stop action. The shortcut window has its own drag
handle. In **Keyboard and touch → Desktop overlays**, preview both positions,
import a PNG or SVG for the controls button, and edit the desktop's shortcut
keys. A mouse can use pointer capture.

The built-in terminal renders 256 colors, accepts compatible Kitty
keyboard sequences and supports OSC 11 for its background and OSC 9;4 for
progress. Its palette can track the app theme or use a stored scheme.
At the top right of the workspace terminal, the fullscreen icon expands
the current session and captures keyboard input. Android Back or a shell exit
returns to the workspace. The first tap on the embedded terminal captures
keyboard input. Further taps reach terminal applications that have enabled
mouse reporting. Tapping outside releases keyboard input.
The shortcut strip is available in the embedded and fullscreen terminal.
By default it hides when a hardware typing keyboard is connected.
In **Keyboard and touch → Terminal shortcuts**, set its visibility and
density, reorder the keys, and set each key's label, tap and long-press
actions. Keys scroll horizontally by default. Enable wrapping to flow keys onto
additional rows. You can also insert a row break before any key.
The keyboard button opens or hides the Android IME. Modifier-only shortcuts
apply to the next key. Scroll the strip to reach keys outside the visible area.

Pinch with two fingers to change text size in either the terminal or a log.
**Remember zoom level** saves the final size for interactive terminals.
Read-only logs keep their zoom only while open. In **Appearance**, order
terminal fonts by priority, for example Fira Code followed by Noto Sans Mono
CJK. The workbench terminal height is a share of the available page height.
The slider estimates the visible lines using the current orientation and
font size. Appearance also includes the Nerd Font and terminal palette
catalogs.
