# Device bridges

Use **Settings → Device bridge** to choose Android permissions and per-session
options. Chroot and PRoot clients connect to Unix sockets served by Walden.
Android keeps control of network connections, Bluetooth pairing and USB
authorization.

## Status sync

A session-private System D-Bus presents read-only NetworkManager, BlueZ and
UPower interfaces. The Android side sends snapshots as MessagePack over a
Unix `SOCK_SEQPACKET` socket. On the Linux side, standard clients such as
`nmcli` and `bluetoothctl` can query those interfaces. The session needs
`dbus-daemon` and Python 3. To inspect the underlying snapshot, run:

```sh
python3 /tmp/workspace-system/workspace_state.py
```

Wi-Fi SSID and scan results depend on the Android location permission.
Paired Bluetooth devices depend on **Nearby devices**. Shizuku or an open
Chroot session can provide a read-only fallback for some Android radio
states. Availability varies with the device firmware.

With Shizuku authorized, PRoot can read an updated `stat`, `meminfo`,
`loadavg` and `uptime` snapshot at 750 ms intervals when Android permits
it. The Chroot runtime can expose corresponding read-only data directly.

## Audio, camera and USB

Call the session utility with `python3 /tmp/workspace-host/workspace-device.py`.

| Subcommand | Data |
| --- | --- |
| `status` | Android status from the session socket |
| `speaker` | Reads 48 kHz, signed 16-bit little-endian stereo PCM from stdin |
| `microphone` | Writes 48 kHz, signed 16-bit little-endian mono PCM |
| `camera [--front] [--video]` | JPEG image or MJPEG stream |
| `camera-node [--front]` | PipeWire video node using GStreamer |
| `usb -- program …` | USB descriptor for an authorized device in `WORKSPACE_USB_FD` |

The default speaker mode enables Android's media route for Chroot. You can
enable it explicitly in PRoot. Android reports the available routes and
manages the internal speaker array. Linux audio integration uses session
instances of PipeWire, WirePlumber and `pipewire-pulse`, and uses `pactl`
for node setup. The camera node needs the GStreamer JPEG and PipeWire plugins.

In USB automatic mode Android requests permission for new devices while
Walden is in the foreground. HID input follows Android's input stack.
Programs using the raw usbfs descriptor need to support receiving an
already-open file descriptor. This applies to USB storage tools too.

## Clipboard

With the Android window focused, plain text of up to 256 KiB can transfer
in both directions. Walden skips clips tagged sensitive by Android. The
Linux side uses Python 3, `wl-copy` and `wl-paste`.
