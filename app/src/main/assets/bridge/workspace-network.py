"""Read-only desktop D-Bus views of Android's radio state."""
import asyncio
import json
import logging
import math
from pathlib import Path

from dbus_fast import DBusError, Message, Variant
from dbus_fast.aio import MessageBus
from dbus_fast.constants import MessageType, PropertyAccess
from dbus_fast.service import ServiceInterface, dbus_property, method

NM = "org.freedesktop.NetworkManager"
BASE = "/org/freedesktop/NetworkManager"
WIFI = BASE + "/Devices/1"
AP = BASE + "/AccessPoint/1"
CONNECTION = BASE + "/ActiveConnection/1"
BLUEZ = "org.bluez"
OBJECT_MANAGER = "org.freedesktop.DBus.ObjectManager"
ADAPTER = "/org/bluez/hci0"
REDACTED_ADDRESS = "02:00:00:00:00:00"
SNAPSHOT = Path("/tmp/workspace-host/status.json")


def read_only_property(name, signature):
    def get(self):
        return self.values[name]

    get.__name__ = name
    get.__annotations__ = {"return": signature}
    return dbus_property(access=PropertyAccess.READ, name=name)(get)


class View(ServiceInterface):
    def __init__(self, interface, values):
        self.values = values
        super().__init__(interface)

    def update(self, values):
        changed = {key: value for key, value in values.items() if self.values.get(key) != value}
        self.values = values
        if changed:
            self.emit_properties_changed(changed)


class Manager(View):
    @method()
    def GetDevices(self) -> 'ao':
        return self.values["Devices"]

    @method()
    def GetAllDevices(self) -> 'ao':
        return self.values["Devices"]

    @method()
    def GetPermissions(self) -> 'a{ss}':
        return {NM + "." + action: "no" for action in (
            "enable-disable-network", "enable-disable-wifi", "wifi.scan", "network-control",
            "settings.modify.system", "settings.modify.own",
        )}


class Wireless(View):
    @method()
    def GetAccessPoints(self) -> 'ao':
        return self.values["AccessPoints"]

    @method()
    def GetAllAccessPoints(self) -> 'ao':
        return self.values["AccessPoints"]

    @method()
    def RequestScan(self, options: 'a{sv}'):
        raise DBusError(NM + ".PermissionDenied", "Wi-Fi is managed by Android")


class Settings(View):
    @method()
    def ListConnections(self) -> 'ao':
        return []


class Adapter(View):
    @method()
    def StartDiscovery(self):
        raise DBusError("org.bluez.Error.NotAuthorized", "Bluetooth is managed by Android")

    @method()
    def StopDiscovery(self):
        raise DBusError("org.bluez.Error.NotAuthorized", "Bluetooth is managed by Android")


class Exporter:
    def __init__(self, bus, object_manager=False):
        self.bus = bus
        self.views = {}
        self.object_manager = object_manager
        if object_manager:
            # dbus-fast advertises its standard ObjectManager only at exported paths.
            bus.export("/", ServiceInterface("org.bluez.Workspace"))

    def view(self, path, interface, fields, base=View):
        key = (path, interface)
        values = {name: value for name, (_signature, value) in fields.items()}
        current = self.views.get(key)
        if current is None:
            properties = {name: read_only_property(name, signature) for name, (signature, _) in fields.items()}
            cls = type(interface.rsplit(".", 1)[-1], (base,), properties)
            current = cls(interface, values)
            self.views[key] = current
            self.bus.export(path, current)
            if self.object_manager:
                props = {name: Variant(signature, value) for name, (signature, value) in fields.items()}
                self.bus.send(Message.new_signal("/", OBJECT_MANAGER, "InterfacesAdded",
                                                 "oa{sa{sv}}", [path, {interface: props}]))
        else:
            current.update(values)

    def remove(self, path, interface):
        view = self.views.pop((path, interface), None)
        if view is not None:
            self.bus.unexport(path, view)
            if self.object_manager:
                self.bus.send(Message.new_signal("/", OBJECT_MANAGER, "InterfacesRemoved",
                                                 "oas", [path, [interface]]))


def wifi_views(exporter, wifi):
    enabled = bool(wifi.get("enabled"))
    connected = enabled and bool(wifi.get("connected"))
    validated = connected and bool(wifi.get("validated"))
    label = str(wifi.get("ssid") or "Android Wi-Fi")[:32]
    strength = max(0, min(100, math.floor((int(wifi.get("rssiDbm", -100)) + 100) * 100 / 45)))
    exporter.view(AP, NM + ".AccessPoint", {
        "Ssid": ("ay", label.encode()[:32]), "Strength": ("y", strength),
        "HwAddress": ("s", REDACTED_ADDRESS), "Frequency": ("u", int(wifi.get("frequencyMHz", 0))),
        "Flags": ("u", 0), "WpaFlags": ("u", 0), "RsnFlags": ("u", 0), "Mode": ("u", 2),
        "MaxBitrate": ("u", int(wifi.get("linkSpeedMbps", 0)) * 1000), "LastSeen": ("i", -1),
    })
    exporter.view(CONNECTION, NM + ".Connection.Active", {
        "Id": ("s", label), "Uuid": ("s", "workspace-android-wifi"), "Type": ("s", "802-11-wireless"),
        "Devices": ("ao", [WIFI]), "Connection": ("o", "/"), "SpecificObject": ("o", AP),
        "State": ("u", 2 if connected else 4), "Default": ("b", connected), "Default6": ("b", False),
        "Vpn": ("b", False),
    })
    exporter.view(WIFI, NM + ".Device", {
        "DeviceType": ("u", 2), "Interface": ("s", "wlan0"), "IpInterface": ("s", "wlan0"),
        "Managed": ("b", True), "HwAddress": ("s", REDACTED_ADDRESS),
        "State": ("u", 100 if connected else 30 if enabled else 20),
        "StateReason": ("(uu)", [100 if connected else 30 if enabled else 20, 0]),
        "ActiveConnection": ("o", CONNECTION if connected else "/"), "AvailableConnections": ("ao", []),
        "Ip4Config": ("o", "/"), "Ip6Config": ("o", "/"),
    })
    exporter.view(WIFI, NM + ".Device.Wireless", {
        "AccessPoints": ("ao", [AP] if connected else []), "ActiveAccessPoint": ("o", AP if connected else "/"),
        "HwAddress": ("s", REDACTED_ADDRESS), "PermHwAddress": ("s", REDACTED_ADDRESS),
        "Bitrate": ("u", int(wifi.get("linkSpeedMbps", 0)) * 1000), "Mode": ("u", 2),
        "WirelessCapabilities": ("u", 0), "LastScan": ("x", -1),
    }, Wireless)
    exporter.view(BASE + "/Settings", NM + ".Settings", {
        "Connections": ("ao", []), "CanModify": ("b", False),
    }, Settings)
    exporter.view(BASE, NM, {
        "Devices": ("ao", [WIFI]), "AllDevices": ("ao", [WIFI]), "NetworkingEnabled": ("b", True),
        "WirelessEnabled": ("b", enabled), "WirelessHardwareEnabled": ("b", True),
        "WwanEnabled": ("b", False), "WwanHardwareEnabled": ("b", False),
        "PrimaryConnection": ("o", CONNECTION if connected else "/"),
        "ActiveConnections": ("ao", [CONNECTION] if connected else []),
        "State": ("u", 70 if validated else 60 if connected else 20),
        "Connectivity": ("u", 4 if validated else 3 if connected else 1), "Version": ("s", "1.0"),
    }, Manager)


def bluetooth_views(exporter, bluetooth):
    granted = bool(bluetooth.get("permission"))
    device_interface = BLUEZ + ".Device1"
    current = set()
    for item in bluetooth.get("devices", []):
        address = item["id"]
        path = ADAPTER + "/dev_" + address.replace(":", "_")
        current.add(path)
        exporter.view(path, device_interface, {
            "Address": ("s", address), "AddressType": ("s", "public"),
            "Name": ("s", item["name"]), "Alias": ("s", item["name"]),
            "Adapter": ("o", ADAPTER), "Connected": ("b", item["connected"]),
            "Paired": ("b", True), "Bonded": ("b", True), "Trusted": ("b", True),
            "Blocked": ("b", False), "ServicesResolved": ("b", item["connected"]),
            "Icon": ("s", item.get("icon", "")), "UUIDs": ("as", []),
        })
    for path, interface in list(exporter.views):
        if interface == device_interface and path not in current:
            exporter.remove(path, interface)
    if bluetooth.get("available"):
        label = "Android Bluetooth" if granted else "Android Bluetooth (permission required)"
        exporter.view(ADAPTER, BLUEZ + ".Adapter1", {
            "Address": ("s", REDACTED_ADDRESS), "AddressType": ("s", "public"),
            "Alias": ("s", label), "Name": ("s", label), "Powered": ("b", bluetooth.get("state") == "on"),
            "PowerState": ("s", bluetooth.get("state", "off")), "Discoverable": ("b", False),
            "Pairable": ("b", False), "Discovering": ("b", False), "UUIDs": ("as", []),
        }, Adapter)
    else:
        exporter.remove(ADAPTER, BLUEZ + ".Adapter1")


async def serve():
    import os
    address = os.environ["DBUS_SYSTEM_BUS_ADDRESS"]
    nm_bus = await MessageBus(bus_address=address).connect()
    bt_bus = await MessageBus(bus_address=address).connect()
    for bus in (nm_bus, bt_bus):
        bus.add_message_handler(refuse_writes)
    nm, bt = Exporter(nm_bus), Exporter(bt_bus, object_manager=True)
    last = None
    named = False
    while True:
        try:
            sample = SNAPSHOT.read_bytes()
            if sample != last:
                data = json.loads(sample)
                wifi_views(nm, data["wifi"])
                bluetooth_views(bt, data["bluetooth"])
                last = sample
                if not named:
                    await nm_bus.request_name(NM)
                    await bt_bus.request_name(BLUEZ)
                    named = True
                    print("Workspace: Android Wi-Fi and Bluetooth D-Bus views ready", flush=True)
        except (OSError, ValueError, KeyError) as error:
            logging.debug("Waiting for Android radio snapshot: %s", error)
        await asyncio.sleep(1)


def refuse_writes(message):
    if message.message_type != MessageType.METHOD_CALL:
        return None
    if (message.interface == "org.freedesktop.DBus.Properties" and message.member == "Set") or message.member in (
        "RequestScan", "StartDiscovery", "StopDiscovery", "Connect", "Disconnect", "Pair", "RemoveDevice",
    ):
        return Message.new_error(message, "org.freedesktop.DBus.Error.AccessDenied",
                                 "This read-only status comes from Android")
    return None


if __name__ == "__main__":
    asyncio.run(serve())
