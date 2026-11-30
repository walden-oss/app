"""Read-only NetworkManager, BlueZ and UPower services for the private guest system bus."""
import asyncio
import logging
import math
import os
import re
import sys
import uuid
from pathlib import Path

from dbus_fast import DBusError, Message, Variant
from dbus_fast.aio import MessageBus
from dbus_fast.constants import MessageType, PropertyAccess, RequestNameReply
from workspace_state import read_state
from dbus_fast.service import ServiceInterface, dbus_property, method

NM = "org.freedesktop.NetworkManager"
BASE = "/org/freedesktop/NetworkManager"
WIFI = BASE + "/Devices/1"
AP = BASE + "/AccessPoint/1"
CONNECTION = BASE + "/ActiveConnection/1"
NM_SETTINGS = BASE + "/Settings"
PROFILE = NM_SETTINGS + "/1"
IP4 = BASE + "/IP4Config/1"
IP6 = BASE + "/IP6Config/1"
BLUEZ = "org.bluez"
OBJECT_MANAGER = "org.freedesktop.DBus.ObjectManager"
ADAPTER = "/org/bluez/hci0"
REDACTED_ADDRESS = "02:00:00:00:00:00"
POWER = "org.freedesktop.UPower"
POWER_ROOT = "/org/freedesktop/UPower"
POWER_DISPLAY = POWER_ROOT + "/devices/DisplayDevice"
POWER_BATTERY = POWER_ROOT + "/devices/battery_BAT0"
POWER_AC = POWER_ROOT + "/devices/line_power_AC"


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
        return self.values["Connections"]


class ConnectionSettings(View):
    @method()
    def GetSettings(self) -> 'a{sa{sv}}':
        return self.connection

    @method()
    def GetSecrets(self, setting_name: 's') -> 'a{sa{sv}}':
        return {}


class PowerManager(View):
    @method()
    def EnumerateDevices(self) -> 'ao':
        return self.devices

    @method()
    def GetDisplayDevice(self) -> 'o':
        return POWER_DISPLAY

    @method()
    def GetCriticalAction(self) -> 's':
        return "Ignore"


class Adapter(View):
    @method()
    def StartDiscovery(self):
        raise DBusError("org.bluez.Error.NotAuthorized", "Bluetooth is managed by Android")

    @method()
    def StopDiscovery(self):
        raise DBusError("org.bluez.Error.NotAuthorized", "Bluetooth is managed by Android")


class Exporter:
    def __init__(self, bus, manager_path=None):
        self.bus = bus
        self.views = {}
        self.manager_path = manager_path
        if manager_path is not None:
            # dbus-fast exposes GetManagedObjects on exported paths.
            bus.export(manager_path, ServiceInterface("local.workspace.SystemObjects"))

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
            if self.manager_path is not None:
                props = {name: Variant(signature, value) for name, (signature, value) in fields.items()}
                self.bus.send(Message.new_signal(self.manager_path, OBJECT_MANAGER, "InterfacesAdded",
                                                 "oa{sa{sv}}", [path, {interface: props}]))
        else:
            current.update(values)
        return current

    def remove(self, path, interface):
        view = self.views.pop((path, interface), None)
        if view is not None:
            self.bus.unexport(path, view)
            if self.manager_path is not None:
                self.bus.send(Message.new_signal(self.manager_path, OBJECT_MANAGER, "InterfacesRemoved",
                                                 "oas", [path, [interface]]))


def ip_view(exporter, value, connected, path, interface):
    addresses = value.get("addresses", []) if connected else []
    if not addresses:
        exporter.remove(path, interface)
        return "/"
    exporter.view(path, interface, {
        "AddressData": ("aa{sv}", [{"address": Variant("s", address["address"]),
                                    "prefix": Variant("u", int(address["prefix"]))}
                                   for address in addresses]),
        "Gateway": ("s", value.get("gateway", "")), "RouteData": ("aa{sv}", []),
    })
    return path


def wifi_views(exporter, wifi, network):
    available = bool(wifi.get("available"))
    enabled = available and bool(wifi.get("enabled"))
    connected = enabled and bool(wifi.get("connected"))
    default = connected and bool(network.get("wifiDefault"))
    online = bool(network.get("online"))
    validated = bool(network.get("validated"))
    ssid = str(wifi.get("ssid", "")).encode()[:32]
    label = ssid.decode(errors="replace") or "Android Wi-Fi"
    interface = str(wifi.get("interface") or "wlan0")
    address = str(wifi.get("bssid") or REDACTED_ADDRESS)
    link_uuid = str(uuid.uuid5(uuid.NAMESPACE_OID, "workspace:" + address + ":" + label))
    bitrate = int(wifi.get("linkSpeedMbps", 0)) * 1000
    ap_interface = NM + ".AccessPoint"
    active_interface = NM + ".Connection.Active"
    profile_interface = NM + ".Settings.Connection"
    ip4 = ip_view(exporter, wifi.get("ip4", {}), connected, IP4, NM + ".IP4Config")
    ip6 = ip_view(exporter, wifi.get("ip6", {}), connected, IP6, NM + ".IP6Config")
    points = {}
    scan = wifi.get("accessPoints", []) if enabled else []
    observed = next((item for item in scan if item.get("bssid") == address), {})
    if connected:
        points[AP] = {**observed, **wifi, "bssid": address}
    for item in scan:
        bssid = item.get("bssid", "")
        if bssid == address or not re.fullmatch(r"(?:[0-9A-F]{2}:){5}[0-9A-F]{2}", bssid):
            continue
        points[BASE + "/AccessPoint/" + str(2 + int(bssid.replace(":", ""), 16))] = item
    for path, item in points.items():
        exporter.view(path, ap_interface, access_point_properties(item))
    if connected:
        settings = exporter.view(PROFILE, profile_interface, {
            "Unsaved": ("b", True), "Flags": ("u", 1), "Filename": ("s", ""),
        }, ConnectionSettings)
        settings.connection = {
            "connection": {"id": Variant("s", label), "uuid": Variant("s", link_uuid),
                           "type": Variant("s", "802-11-wireless"), "read-only": Variant("b", True)},
            "802-11-wireless": {"ssid": Variant("ay", ssid), "mode": Variant("s", "infrastructure")},
        }
        exporter.view(CONNECTION, active_interface, {
            "Id": ("s", label), "Uuid": ("s", link_uuid), "Type": ("s", "802-11-wireless"),
            "Devices": ("ao", [WIFI]), "Connection": ("o", PROFILE), "SpecificObject": ("o", AP),
            "State": ("u", 2), "StateFlags": ("u", 0), "Default": ("b", default), "Default6": ("b", False),
            "Vpn": ("b", False), "Master": ("o", "/"), "Controller": ("o", "/"),
            "Ip4Config": ("o", ip4), "Ip6Config": ("o", ip6), "Dhcp4Config": ("o", "/"), "Dhcp6Config": ("o", "/"),
        })
    if available:
        state = 100 if connected else 30 if enabled else 20
        exporter.view(WIFI, NM + ".Device", {
            "DeviceType": ("u", 2), "Interface": ("s", interface), "IpInterface": ("s", interface),
            "Managed": ("b", True), "Real": ("b", True), "Driver": ("s", "android"),
            "HwAddress": ("s", REDACTED_ADDRESS), "Capabilities": ("u", 1), "Autoconnect": ("b", False),
            "State": ("u", state), "StateReason": ("(uu)", [state, 0]),
            "ActiveConnection": ("o", CONNECTION if connected else "/"),
            "AvailableConnections": ("ao", [PROFILE] if connected else []),
            "Ip4Config": ("o", ip4), "Ip6Config": ("o", ip6), "Dhcp4Config": ("o", "/"), "Dhcp6Config": ("o", "/"),
            "Ip4Connectivity": ("u", 4 if validated else 3 if connected else 1), "Ip6Connectivity": ("u", 0),
        })
        exporter.view(WIFI, NM + ".Device.Wireless", {
            "AccessPoints": ("ao", list(points)), "ActiveAccessPoint": ("o", AP if connected else "/"),
            "HwAddress": ("s", REDACTED_ADDRESS), "PermHwAddress": ("s", REDACTED_ADDRESS),
            "Bitrate": ("u", bitrate), "Mode": ("u", 2),
            "WirelessCapabilities": ("u", 0), "LastScan": ("x", int(wifi.get("scanMs", -1))),
        }, Wireless)
    else:
        exporter.remove(WIFI, NM + ".Device.Wireless")
        exporter.remove(WIFI, NM + ".Device")
    exporter.view(NM_SETTINGS, NM + ".Settings", {
        "Connections": ("ao", [PROFILE] if connected else []), "CanModify": ("b", False),
        "Hostname": ("s", ""),
    }, Settings)
    exporter.view(BASE, NM, {
        "Devices": ("ao", [WIFI] if available else []), "AllDevices": ("ao", [WIFI] if available else []),
        "NetworkingEnabled": ("b", True), "WirelessEnabled": ("b", enabled), "WirelessHardwareEnabled": ("b", available),
        "WwanEnabled": ("b", False), "WwanHardwareEnabled": ("b", False),
        "PrimaryConnection": ("o", CONNECTION if default else "/"),
        "PrimaryConnectionType": ("s", "802-11-wireless" if default else ""),
        "ActiveConnections": ("ao", [CONNECTION] if connected else []),
        "State": ("u", 70 if validated else 60 if online else 50 if connected else 20),
        "Connectivity": ("u", 4 if validated else 3 if online else 1),
        "Startup": ("b", False), "ConnectivityCheckAvailable": ("b", False), "ConnectivityCheckEnabled": ("b", False),
        "Metered": ("u", 0), "Version": ("s", "1.0.0"),
    }, Manager)
    if not connected:
        exporter.remove(CONNECTION, active_interface)
        exporter.remove(PROFILE, profile_interface)
    for path, interface in list(exporter.views):
        if interface == ap_interface and path not in points:
            exporter.remove(path, interface)


def access_point_properties(item):
    kinds = item.get("securityTypes") or [int(item.get("security", -1))]
    key_management = 0
    for kind in kinds:
        key_management |= {2: 0x100, 3: 0x200, 4: 0x400, 5: 0x2000, 6: 0x800, 9: 0x200}.get(kind, 0)
    strength = max(0, min(100, math.floor((int(item.get("rssiDbm", -100)) + 100) * 100 / 45)))
    return {
        "Ssid": ("ay", str(item.get("ssid", "")).encode()[:32]),
        "Strength": ("y", strength), "HwAddress": ("s", item["bssid"]),
        "Frequency": ("u", int(item.get("frequencyMHz", 0))),
        "Flags": ("u", int(any(kind > 0 for kind in kinds))),
        "WpaFlags": ("u", 0), "RsnFlags": ("u", key_management), "Mode": ("u", 2),
        "MaxBitrate": ("u", int(item.get("linkSpeedMbps", 0)) * 1000),
        "LastSeen": ("i", int(item.get("lastSeenMs", -1)) // 1000),
    }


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
            "Paired": ("b", item.get("paired", False)), "Bonded": ("b", item.get("paired", False)), "Trusted": ("b", False),
            "Blocked": ("b", False), "ServicesResolved": ("b", item["connected"]),
            "Icon": ("s", item.get("icon", "")), "UUIDs": ("as", []),
        })
    for path, interface in list(exporter.views):
        if interface == device_interface and path not in current:
            exporter.remove(path, interface)
    if bluetooth.get("available"):
        label = "Android Bluetooth" if granted or "state" in bluetooth else "Android Bluetooth (permission required)"
        exporter.view(ADAPTER, BLUEZ + ".Adapter1", {
            "Address": ("s", REDACTED_ADDRESS), "AddressType": ("s", "public"),
            "Alias": ("s", label), "Name": ("s", label), "Powered": ("b", bluetooth.get("state") == "on"),
            "PowerState": ("s", {"turning-on": "off-enabling", "turning-off": "on-disabling"}
                           .get(bluetooth.get("state"), bluetooth.get("state", "off"))), "Discoverable": ("b", False),
            "Pairable": ("b", False), "Discovering": ("b", False), "UUIDs": ("as", []),
        }, Adapter)
    else:
        exporter.remove(ADAPTER, BLUEZ + ".Adapter1")


def power_views(exporter, power):
    present = bool(power.get("present"))
    plugged = bool(power.get("plugged"))
    status = {2: 1, 3: 2, 4: 5 if plugged else 6, 5: 4}.get(power.get("status"), 0)
    percent = float(power.get("percentage", 0))
    icon_step = max(0, min(100, round(percent / 10) * 10))
    warning = (4 if percent <= 5 else 3 if percent <= 15 else 1) if present and not plugged else 1
    manager = exporter.view(POWER_ROOT, POWER, {
        "DaemonVersion": ("s", "1.0.0"), "OnBattery": ("b", present and not plugged),
        "LidIsClosed": ("b", False), "LidIsPresent": ("b", False),
    }, PowerManager)
    manager.devices = [POWER_BATTERY, POWER_AC] if present else [POWER_AC]
    battery = {
        "Type": ("u", 2), "PowerSupply": ("b", True), "IsPresent": ("b", present),
        "Technology": ("u", 0), "State": ("u", status), "Percentage": ("d", percent),
        "Voltage": ("d", float(power.get("voltageMv", 0)) / 1000),
        "Temperature": ("d", float(power.get("temperatureDeciC", 0)) / 10),
        "Energy": ("d", 0.0), "EnergyEmpty": ("d", 0.0), "EnergyFull": ("d", 0.0),
        "EnergyRate": ("d", 0.0), "TimeToEmpty": ("x", 0), "TimeToFull": ("x", 0),
        "IconName": ("s", f"battery-level-{icon_step}{'-charging' if status == 1 else ''}-symbolic"),
        "WarningLevel": ("u", warning), "Model": ("s", "Android battery"),
        "NativePath": ("s", "BAT0"), "IsRechargeable": ("b", True),
    }
    exporter.view(POWER_DISPLAY, POWER + ".Device", battery)
    if present:
        exporter.view(POWER_BATTERY, POWER + ".Device", battery)
    else:
        exporter.remove(POWER_BATTERY, POWER + ".Device")
    exporter.view(POWER_AC, POWER + ".Device", {
        "Type": ("u", 1), "PowerSupply": ("b", True), "Online": ("b", plugged),
        "NativePath": ("s", "AC"), "Model": ("s", "Android power supply"),
    })


async def serve(ready):
    address = os.environ["DBUS_SYSTEM_BUS_ADDRESS"]
    nm_bus = await MessageBus(bus_address=address).connect()
    bt_bus = await MessageBus(bus_address=address).connect()
    power_bus = await MessageBus(bus_address=address).connect()
    for bus in (nm_bus, bt_bus, power_bus):
        bus.add_message_handler(refuse_writes)
    nm, bt, power = Exporter(nm_bus, "/org/freedesktop"), Exporter(bt_bus, "/"), Exporter(power_bus)
    named = False
    while True:
        try:
            data = await asyncio.to_thread(read_state)
            wifi_views(nm, data["wifi"], data["network"])
            bluetooth_views(bt, data["bluetooth"])
            power_views(power, data["power"])
            if not named:
                for bus, name in ((nm_bus, NM), (bt_bus, BLUEZ), (power_bus, POWER)):
                    if await bus.request_name(name) != RequestNameReply.PRIMARY_OWNER:
                        raise RuntimeError(f"could not own {name}")
                ready.touch()
                named = True
                print("Workspace: NetworkManager, BlueZ and UPower status services ready", flush=True)
        except (OSError, ValueError, KeyError) as error:
            logging.debug("Waiting for Android state: %s", error)
        await asyncio.sleep(1.5)


def refuse_writes(message):
    if message.message_type != MessageType.METHOD_CALL:
        return None
    if (message.interface == "org.freedesktop.DBus.Properties" and message.member == "Set") or message.member in (
        "RequestScan", "StartDiscovery", "StopDiscovery", "Connect", "Disconnect", "Pair", "RemoveDevice",
        "Enable", "ActivateConnection", "AddAndActivateConnection", "AddAndActivateConnection2",
        "DeactivateConnection", "AddConnection", "AddConnection2", "Delete", "Update", "Update2",
    ):
        return Message.new_error(message, "org.freedesktop.DBus.Error.AccessDenied",
                                 "This read-only status comes from Android")
    return None


if __name__ == "__main__":
    asyncio.run(serve(Path(sys.argv[1])))
