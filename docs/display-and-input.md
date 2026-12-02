# Display, graphics and input

Walden provides a Wayland server and submits frames to an Android surface.
The basic transport is shared memory (SHM). A compatible PanVK WSI build can
render into an Android Hardware Buffer (AHB). The compositor imports and
submits the same buffer and returns it after consumption. Acquire fences
can be transferred on supported paths. The optional nested heap exposes
only the whitelisted `/dev/dma_heap/system` character device in Chroot.

Applications opened from the native picker connect directly to Walden's
Wayland socket. Each xdg toplevel gets a resizable Android document task.
The window uses the guest title and application icon in Recents. On devices
with freeform or split-screen support, resize and arrange these windows with
Android's window controls. Menus and other popup surfaces follow their
parent window. Android Back dismisses a menu or requests that the guest
close its window. Wayland text fields can open the Android keyboard. In
pointer or trackpad mode, swipe down with three fingers to toggle it manually.

A foreground service owns the Wayland servers and guest processes while
their document tasks are open. The session notification can stop the
running Linux applications together.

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

**Settings → Linux session → Mesa driver file** lists Linux ICDs from
ZenithBlue and Banners that work across glibc distributions. Android
packages from Banners, JimVulkan, nihui and ZenithBlue are available for
export. Each package targets a GPU family and ABI. Under **Driver releases**,
turn on **Hide drivers incompatible with this device** to filter the catalog.

Open a container's driver settings to browse its compatible Linux packages,
including LFDev and drivers shared by glibc distributions. Walden selects
the distro, version and ABI from the root filesystem. **Show all drivers**
in **Driver releases** exposes the distro and version selectors.
Swipe a cached package to reveal its remove action.

PanVK kbase uses `/dev/mali0` and Turnip KGSL uses `/dev/kgsl-3d0`.
Chroot mounts the Android-side cached payload read-only for the session.
Walden generates fresh ICD and loader paths under the session's temporary
directory. PRoot uses software rendering
if Android denies access to the required GPU device. Walden uses the
guest Vulkan loader when installed and stages a compatible ARM64 loader
for the session when it is missing. The fallback loaders are built from
Debian and Alpine packages. Driver injection leaves the root filesystem
untouched. Select the container's existing driver for an in-place Mesa
or AHB configuration.

A downloaded or imported PanVK package that implements Walden's AHB WSI
protocol can use **Direct AHB output** in Chroot. The driver still controls
which transport it can negotiate. The per-session log reports whether
frames used AHB or SHM.

### Graphics performance

The **Linux session → Graphics performance** settings apply to the next
desktop session. Set them globally or override them for an individual
container. The tuning switches are off by default.

- **Vulkan DMA-BUF import** accepts single-plane linear RGB buffers that the
  Android Vulkan driver can import. Walden caches imports for the lifetime of
  each Wayland buffer, then copies on the GPU into reusable Android hardware
  buffers. The client can reuse its buffer once the GPU copy finishes. The
  output slot stays leased until Android releases it. Existing AHB
  swapchains keep their direct path. SHM remains available on devices
  without a compatible Vulkan importer.
- **Assume linear layout** also accepts implicit modifiers. Use it with
  drivers that are known to export linear images, such as the current
  Alhkxsj PanVK kbase build. Explicitly tiled buffers need their own importer.
- **Follow Android display timing** uses Android FrameTimeline for on-demand
  presentation. The session retains a timer fallback when Android pauses
  frame callbacks.
- **Pace Mesa Vulkan clients** requests FIFO presentation for desktop
  commands. An explicit `MESA_VK_WSI_PRESENT_MODE` in the launch environment
  takes precedence. Keep pacing off for unrestricted throughput tests.
- **Vectorized shared-memory copies** uses NEON or SSE2 where available for
  SHM color conversion. Direct AHB and Vulkan DMA-BUF sessions skip this code.

Session rate logs report SHM, direct AHB and Vulkan DMA-BUF submissions
separately. These counters describe submissions to Android. Display timing
still depends on the active Android mode and SurfaceFlinger.

### Chroot device allowlist

**Settings → Linux session → Chroot device allowlist** controls which GPU
devices and DMA heaps a Chroot session can open. Containers that can use
Chroot can override these settings individually.

- **GPU passthrough** exposes the device used by the selected hardware driver.
  Turn it off to launch desktop sessions with software rendering.
- **DMA heap → Auto** shares `/dev/dma_heap/system` with hardware GPU sessions
  when the host provides it, including headless workloads. **Enabled** requires
  the node for every Chroot session, including shells. **Off** omits DMA heaps.
- **Uncached DMA heap** also requires `/dev/dma_heap/system-uncached` whenever
  the main heap is shared. Use it for drivers that request uncached buffers.

Walden binds individual character devices into a private `/dev`. The device
policy leaves Android permissions and verified partitions untouched.

For a PanVK package without its own EGL library, Walden can use a Mesa
26.2.7 EGL vendor library built with the [Wayland SHM patch](../scripts/mesa-egl/wayland-zink-kopper.patch).
The patch keeps Zink's Vulkan presentation available when Wayland has no
DRM render node. Walden checks that the guest's linker can load the vendor
and its exact Gallium dependency before selecting it. A configured or
driver-supplied EGL vendor takes precedence. The library is built from
[Mesa 26.2.7](https://archive.mesa3d.org/mesa-26.2.7.tar.xz) with the
[build script](../scripts/mesa-egl/build.sh) for Fedora ARM64.

Fedora, Debian, Ubuntu, Devuan and Alpine installs offer **Install required
packages**, on by default. Walden checks for D-Bus and a loadable Vulkan
loader, then installs missing packages with the container's package manager.
The same action is available in driver settings for an existing supported
container.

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
