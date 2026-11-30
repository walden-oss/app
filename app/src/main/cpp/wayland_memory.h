#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <wayland-server.h>

class WaylandMemory {
public:
    explicit WaylandMemory(wl_display* display);
    ~WaylandMemory();
    bool start(const std::string& path);
private:
    struct Server;
    std::unique_ptr<Server> server;
};
