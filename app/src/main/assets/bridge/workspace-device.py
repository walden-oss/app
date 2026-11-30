#!/usr/bin/env python3
"""Client for the session-local Workspace device IPC."""
import argparse
from array import array
import hashlib
import json
from pathlib import Path
import os
import select
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time

BRIDGE = Path("/tmp/workspace-host")
CLIP_LIMIT = 256 * 1024


def connect(command, payload=None):
    sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    sock.settimeout(10)
    try:
        sock.connect(str(BRIDGE / "device"))
        sock.sendall(command.encode("ascii") + b"\n")
        if payload is not None:
            sock.sendall(payload)
            sock.shutdown(socket.SHUT_WR)
        response = bytearray()
        while len(response) < 1024 and not response.endswith(b"\n"):
            data = sock.recv(1)
            if not data:
                break
            response.extend(data)
        if response != b"OK\n":
            raise RuntimeError(response.decode(errors="replace").strip() or "Device bridge closed")
        sock.settimeout(None)
        return sock
    except BaseException:
        sock.close()
        raise


def transfer(command, source, destination):
    with connect(command) as sock:
        if source is not None:
            while data := source.read(3840):
                sock.sendall(data)
            sock.shutdown(socket.SHUT_WR)
        else:
            with sock.makefile("rb", buffering=0) as stream:
                shutil.copyfileobj(stream, destination, 8192)


def use_usb(command):
    if not command:
        raise RuntimeError("Specify a consumer after usb --")
    descriptors = array("i")
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(4)
        sock.connect(str(BRIDGE / "device"))
        sock.sendall(b"usb\n")
        result, ancillary, _flags, _address = sock.recvmsg(1024, socket.CMSG_SPACE(descriptors.itemsize))
        for level, kind, data in ancillary:
            if level == socket.SOL_SOCKET and kind == socket.SCM_RIGHTS:
                descriptors.frombytes(data[: len(data) - len(data) % descriptors.itemsize])
    try:
        if not result.startswith(b"OK") or len(descriptors) != 1:
            raise RuntimeError(result.decode(errors="replace").strip() or "No USB descriptor was received")
        env = dict(os.environ, WORKSPACE_USB_FD=str(descriptors[0]))
        return subprocess.call(command, env=env, pass_fds=(descriptors[0],))
    finally:
        for descriptor in descriptors:
            os.close(descriptor)


def camera_node(front):
    gst = shutil.which("gst-launch-1.0")
    if not gst:
        raise RuntimeError("Camera node needs GStreamer fdsrc, jpegparse, jpegdec and pipewiresink")
    with connect("camera " + ("front" if front else "back") + " mjpeg") as sock:
        os.set_inheritable(sock.fileno(), True)
        os.execv(gst, [gst, "-q", "fdsrc", f"fd={sock.fileno()}", "do-timestamp=true",
            "!", "image/jpeg,framerate=10/1", "!", "jpegparse",
            "!", "queue", "max-size-buffers=2", "max-size-time=0", "max-size-bytes=0", "leaky=downstream",
            "!", "jpegdec", "!", "videoconvert", "!", "pipewiresink", "mode=provide",
            'stream-properties="props,media.class=(string)Video/Source,media.role=(string)Camera,'
            'node.name=(string)workspace_camera,node.description=(string)Workspace_Android_Camera;"'])


def initialize_noctalia(env):
    cli = shutil.which("noctalia")
    if not cli:
        return
    args = [cli, "msg", "plugins"]
    for _ in range(25):
        result = subprocess.run(args + ["source", "list"], env=env, text=True,
                                capture_output=True, timeout=3)
        if result.returncode == 0:
            if "workspace" not in result.stdout:
                subprocess.run(args + ["source", "add", "workspace", "path", str(BRIDGE / "noctalia")],
                               env=env, check=True, timeout=5)
            subprocess.run(args + ["enable", "workspace/android-status"], env=env, check=True, timeout=5)
            return
        time.sleep(.4)
    print("Workspace: Noctalia IPC is unavailable", file=sys.stderr)


def initialize_audio(env, settings):
    core = shutil.which("pipewire")
    if not core:
        print("Workspace: media bridge needs PipeWire", file=sys.stderr)
        return
    config = next((path for path in (Path("/etc/pipewire/pipewire.conf"),
                                    Path("/usr/share/pipewire/pipewire.conf")) if path.is_file()), None)
    if config is None:
        print("Workspace: PipeWire server configuration is missing", file=sys.stderr)
        return
    with tempfile.TemporaryDirectory(prefix="workspace-pipewire-", dir=env["XDG_RUNTIME_DIR"]) as directory:
        config_dir = Path(directory)
        shutil.copyfile(config, config_dir / "pipewire.conf")
        dropins = config_dir / "pipewire.conf.d"
        dropins.mkdir()
        # The minimal guest /proc makes PipeWire classify all peers as sandboxed.
        # This socket lives inside the session's own runtime directory.
        (dropins / "99-workspace.conf").write_text(
            "module.access.args = { access.legacy = false access.socket = { "
            "workspace-pipewire = unrestricted workspace-pipewire-manager = unrestricted } }\n")
        daemon = subprocess.Popen([core, "-P", "{ module.rt = false }"],
                                  env=dict(env, PIPEWIRE_CONFIG_DIR=directory, PIPEWIRE_CORE="workspace-pipewire"))
        manager = None
        try:
            for _ in range(20):
                if (Path(env["XDG_RUNTIME_DIR"]) / "workspace-pipewire").is_socket():
                    break
                time.sleep(.1)
            else:
                raise RuntimeError("Workspace PipeWire socket did not start")
            if manager_path := shutil.which("wireplumber"):
                policy = config_dir / "wireplumber.conf.d"
                policy.mkdir()
                (policy / "99-workspace.conf").write_text(
                    "wireplumber.profiles = { main = { hardware.audio = disabled "
                    "hardware.bluetooth = disabled hardware.video-capture = disabled "
                    "script.client.access-flatpak = disabled } }\n")
                manager = subprocess.Popen([manager_path], env=dict(env, DISABLE_RTKIT="1",
                    XDG_STATE_HOME=directory,
                    WIREPLUMBER_CONFIG_DIR=f"{directory}:/etc/wireplumber:/usr/share/wireplumber"))
            if settings["speaker"] or settings["microphone"]:
                initialize_pulse(env, settings)
            else:
                daemon.wait()
        finally:
            if manager is not None:
                manager.terminate()
                manager.wait()
            daemon.terminate()
            daemon.wait()


def initialize_pulse(env, settings):
    pactl = shutil.which("pactl")
    pulse = shutil.which("pipewire-pulse")
    if not pactl or not pulse:
        print("Workspace: PipeWire bridge needs pactl (pulseaudio-utils) and pipewire-pulse", file=sys.stderr)
        return
    runtime = Path(env["XDG_RUNTIME_DIR"])
    daemon = subprocess.Popen([pulse], env=dict(env, DISABLE_RTKIT="1"))
    processes = []
    active = []
    try:
        for _ in range(25):
            try:
                if subprocess.run([pactl, "info"], env=env, stdout=subprocess.DEVNULL,
                                  stderr=subprocess.DEVNULL, timeout=1).returncode == 0:
                    break
            except subprocess.TimeoutExpired:
                pass
            time.sleep(.2)
        else:
            print("Workspace: pipewire-pulse is unavailable", file=sys.stderr)
            return

        with tempfile.TemporaryDirectory(prefix="workspace-audio-", dir=runtime) as directory:
            for enabled, module, role, channels in (
                (settings["speaker"], "module-pipe-sink", "speaker", "2"),
                (settings["microphone"], "module-pipe-source", "microphone", "1"),
            ):
                if not enabled:
                    continue
                path = Path(directory) / role
                name = "workspace_" + role
                key = "sink_name" if role == "speaker" else "source_name"
                module_id = subprocess.check_output([pactl, "load-module", module, f"file={path}",
                    f"{key}={name}", "format=s16le", "rate=48000", f"channels={channels}"], env=env,
                    text=True, timeout=5).strip()
                active.append(module_id)
                print(f"Workspace: registered {name} as PipeWire {key.removesuffix('_name')}", flush=True)
                processes.append(subprocess.Popen([sys.executable, __file__, "fifo", role, str(path)], env=env))
                subprocess.run([pactl, f"set-default-{key.removesuffix('_name')}", name],
                               env=env, check=True, timeout=3)
            while all(process.poll() is None for process in processes):
                time.sleep(.5)
    finally:
        for process in processes:
            process.terminate()
        for process in processes:
            process.wait()
        for module_id in active:
            try:
                subprocess.run([pactl, "unload-module", module_id], env=env, check=False, timeout=3)
            except subprocess.SubprocessError:
                pass
        daemon.terminate()
        daemon.wait()


def microphone_running():
    result = subprocess.run(["pactl", "-f", "json", "list", "sources"],
                            capture_output=True, check=True, timeout=2)
    return any(item["name"] == "workspace_microphone" and item["state"] == "RUNNING"
               for item in json.loads(result.stdout))


def forward_microphone(stream):
    if not microphone_running():
        return
    with connect("microphone") as sock:
        deadline = time.monotonic() + .35
        while data := sock.recv(4096):
            data = memoryview(data)
            while data:
                if not select.select([], [stream], [], .35)[1]:
                    return
                data = data[stream.write(data):]
            if time.monotonic() >= deadline:
                if not microphone_running():
                    return
                deadline = time.monotonic() + .35


def forward_fifo(role, path):
    # The FIFO is opened once. Reconnect against the same PipeWire node after pauses.
    # Opening RDWR keeps an idle pipe from blocking startup or reporting EOF.
    with os.fdopen(os.open(path, os.O_RDWR), "r+b", buffering=0) as stream:
        while True:
            try:
                if role == "speaker":
                    first = stream.read(3840)
                    if not first:
                        return
                    with connect(role) as sock:
                        sock.sendall(first)
                        while select.select([stream], [], [], .35)[0] and (data := stream.read(3840)):
                            sock.sendall(data)
                else:
                    forward_microphone(stream)
            except (OSError, RuntimeError, subprocess.SubprocessError, ValueError):
                pass
            time.sleep(.5)


def clipboard_marker():
    return Path(os.environ["XDG_RUNTIME_DIR"]) / ".workspace-clipboard-import"


def clip_fingerprint(data):
    return hashlib.sha256(data).hexdigest()


def push_clipboard():
    if os.environ.get("CLIPBOARD_STATE") not in ("data", None):
        return
    data = sys.stdin.buffer.read(CLIP_LIMIT + 1)
    if not data or len(data) > CLIP_LIMIT or b"\0" in data:
        return
    marker = clipboard_marker()
    if marker.is_file() and marker.read_text() == clip_fingerprint(data):
        return
    try:
        with connect("clipboard set", data):
            pass
    except (OSError, RuntimeError):
        # Focus is required on Android, so background clipboard changes stay local.
        pass


def monitor_clipboard():
    commands = {name: shutil.which(name) for name in ("wl-copy", "wl-paste")}
    if not all(commands.values()):
        print("Workspace: clipboard sync needs wl-clipboard", file=sys.stderr)
        return

    interval = .75
    previous = -1
    watcher = None
    marker = clipboard_marker()
    try:
        while True:
            try:
                with connect(f"clipboard get {previous}") as sock, sock.makefile("rb") as source:
                    result = json.load(source)
                if "text" in result:
                    data = result["text"].encode()
                    marker.write_text(clip_fingerprint(data))
                    subprocess.run([commands["wl-copy"], "--type", "text/plain;charset=utf-8"],
                                   input=data, check=True, timeout=4)
                previous = result.get("revision", previous)
            except (OSError, RuntimeError, subprocess.SubprocessError):
                pass
            if watcher is None:
                watcher = subprocess.Popen([commands["wl-paste"], "--type", "text", "--watch",
                    sys.executable, __file__, "clipboard-push"])
            elif watcher.poll() is not None:
                raise RuntimeError("Niri clipboard watch exited")
            time.sleep(interval)
    finally:
        if watcher is not None and watcher.poll() is None:
            watcher.terminate()
        marker.unlink(missing_ok=True)


def prepare(noctalia, clipboard):
    runtime = Path(os.environ["XDG_RUNTIME_DIR"])
    for _ in range(80):
        # Use the nested compositor, not the Android compositor connection.
        match = next((entry for entry in runtime.glob("niri.wayland-*.sock") if entry.is_socket()), None)
        if match:
            env = os.environ.copy()
            env["WAYLAND_DISPLAY"] = match.name.split(".")[1]
            env["NIRI_SOCKET"] = str(match)
            tasks = []
            if clipboard:
                tasks.append(subprocess.Popen([sys.executable, __file__, "clipboard-monitor"], env=env))
            try:
                if noctalia:
                    try:
                        initialize_noctalia(env)
                    except (OSError, subprocess.SubprocessError) as exc:
                        print(f"Workspace: Noctalia integration failed: {exc}", file=sys.stderr)
                for task in tasks:
                    task.wait()
            finally:
                for task in tasks:
                    if task.poll() is None:
                        task.terminate()
            return
        time.sleep(.25)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("status", "speaker", "microphone"):
        commands.add_parser(name)
    commands.add_parser("clipboard-monitor")
    commands.add_parser("clipboard-push")
    camera = commands.add_parser("camera")
    camera.add_argument("--front", action="store_true")
    camera.add_argument("--video", action="store_true")
    node = commands.add_parser("camera-node")
    node.add_argument("--front", action="store_true")
    usb = commands.add_parser("usb")
    usb.add_argument("consumer", nargs=argparse.REMAINDER)
    worker = commands.add_parser("prepare")
    worker.add_argument("--noctalia", action="store_true")
    worker.add_argument("--clipboard", action="store_true")
    audio = commands.add_parser("audio")
    audio.add_argument("--speaker", action="store_true")
    audio.add_argument("--microphone", action="store_true")
    audio.add_argument("--camera", action="store_true")
    fifo = commands.add_parser("fifo")
    fifo.add_argument("role", choices=("speaker", "microphone"))
    fifo.add_argument("path")
    args = parser.parse_args()
    if args.command == "status":
        with connect("status") as sock, sock.makefile("rb") as reader:
            print(json.dumps(json.load(reader), ensure_ascii=False, indent=2))
    elif args.command == "speaker":
        transfer("speaker", sys.stdin.buffer, None)
    elif args.command == "microphone":
        transfer("microphone", None, sys.stdout.buffer)
    elif args.command == "camera":
        transfer("camera " + ("front" if args.front else "back") + (" mjpeg" if args.video else " jpeg"),
                 None, sys.stdout.buffer)
    elif args.command == "camera-node":
        camera_node(args.front)
    elif args.command == "usb":
        command = args.consumer[1:] if args.consumer[:1] == ["--"] else args.consumer
        raise SystemExit(use_usb(command))
    elif args.command == "fifo":
        forward_fifo(args.role, args.path)
    elif args.command == "clipboard-monitor":
        monitor_clipboard()
    elif args.command == "clipboard-push":
        push_clipboard()
    else:
        def stop(_signum, _frame):
            raise SystemExit(0)
        signal.signal(signal.SIGTERM, stop)
        if args.command == "audio":
            initialize_audio(os.environ.copy(), {"speaker": args.speaker, "microphone": args.microphone})
        else:
            prepare(args.noctalia, args.clipboard)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
