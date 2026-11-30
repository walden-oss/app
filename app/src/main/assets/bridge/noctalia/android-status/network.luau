local function render(status)
  if not status then
    barWidget.setGlyph("wifi-off")
    barWidget.setText("Android")
    barWidget.setTooltip("Workspace host status unavailable")
    return
  end
  local wifi = status.wifi
  local bluetooth = status.bluetooth
  barWidget.setGlyph(wifi.connected and "wifi" or "wifi-off")
  local wireless = if wifi.connected then "connected" elseif wifi.enabled then "on" else "off"
  local bluetoothLabel = if bluetooth.state then bluetooth.state elseif bluetooth.available then "permission needed" else "unavailable"
  local audio = bluetooth.connectedAudioProfiles
  if audio and #audio > 0 then bluetoothLabel = bluetoothLabel .. " · " .. table.concat(audio, ", ") end
  barWidget.setText("Android")
  local signal = if wifi.rssiDbm then " (" .. tostring(wifi.rssiDbm) .. " dBm)" else ""
  barWidget.setTooltip({{ "Wi-Fi", wireless .. signal }, { "Bluetooth", bluetoothLabel }})
end

noctalia.state.watch("android-status", render)

function update()
  noctalia.setUpdateInterval(30000)
  render(noctalia.state.get("android-status"))
end
