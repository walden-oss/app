local function refresh()
  noctalia.readFileAsync("/tmp/workspace-host/status.json", function(raw)
    if raw then
      local ok, value = pcall(noctalia.json.decode, raw)
      if ok then noctalia.state.set("android-status", value) end
    else
      noctalia.state.set("android-status", nil)
    end
  end)
end

function update()
  noctalia.setUpdateInterval(2500)
  refresh()
end

function onIpc(event)
  if event == "refresh" then refresh() end
end
