// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_session.h"

namespace walden::wayland {
namespace {
struct Source {
    Host* host;
    std::vector<std::string> types;
    bool drag_actions = false, used = false;
};
struct Offer {
    Host* host;
    BufferRef source;
    wl_resource* current() const {
        return source.resource == host->selection.resource ? source.resource : nullptr;
    }
};

void destroy(wl_client*, wl_resource* r) { wl_resource_destroy(r); }
const struct wl_data_offer_interface offer_methods = {
    [](wl_client*, wl_resource* r, uint32_t, const char* type) {
        if (auto* source = static_cast<Offer*>(wl_resource_get_user_data(r))->current())
            wl_data_source_send_target(source, type);
    },
    [](wl_client*, wl_resource* r, const char* type, int fd) {
        auto* offer = static_cast<Offer*>(wl_resource_get_user_data(r));
        if (auto* source = offer->current(); source && offer->host->owns(r))
            wl_data_source_send_send(source, type, fd);
        close(fd);
    }, destroy,
    [](wl_client*, wl_resource* r) {
        wl_resource_post_error(r, WL_DATA_OFFER_ERROR_INVALID_FINISH, "Selection offers cannot finish a drag");
    },
    [](wl_client*, wl_resource* r, uint32_t, uint32_t) {
        wl_resource_post_error(r, WL_DATA_OFFER_ERROR_INVALID_OFFER, "Selection offers do not negotiate drag actions");
    }
};

const struct wl_data_source_interface source_methods = {
    [](wl_client*, wl_resource* r, const char* type) {
        auto& types = static_cast<Source*>(wl_resource_get_user_data(r))->types;
        if (types.size() < 128) types.emplace_back(type);
    }, destroy,
    [](wl_client*, wl_resource* r, uint32_t actions) {
        auto* source = static_cast<Source*>(wl_resource_get_user_data(r));
        constexpr auto valid = WL_DATA_DEVICE_MANAGER_DND_ACTION_COPY | WL_DATA_DEVICE_MANAGER_DND_ACTION_MOVE |
            WL_DATA_DEVICE_MANAGER_DND_ACTION_ASK;
        if (actions & ~valid) wl_resource_post_error(r, WL_DATA_SOURCE_ERROR_INVALID_ACTION_MASK, "Invalid drag actions");
        else if (source->used || source->drag_actions)
            wl_resource_post_error(r, WL_DATA_SOURCE_ERROR_INVALID_SOURCE, "Data source already assigned");
        else source->drag_actions = true;
    }
};

const struct wl_data_device_interface device_methods = {
    [](wl_client*, wl_resource*, wl_resource* source, wl_resource*, wl_resource*, uint32_t) {
        if (source) {
            static_cast<Source*>(wl_resource_get_user_data(source))->used = true;
            wl_data_source_send_cancelled(source);
        }
    },
    [](wl_client*, wl_resource* r, wl_resource* source, uint32_t) {
        auto* host = static_cast<Host*>(wl_resource_get_user_data(r));
        if (!host->owns(r) || host->selection.resource == source) return;
        if (source) {
            auto* offered = static_cast<Source*>(wl_resource_get_user_data(source));
            if (offered->drag_actions || offered->used) {
                wl_resource_post_error(source, WL_DATA_SOURCE_ERROR_INVALID_SOURCE, "Invalid selection source");
                return;
            }
            offered->used = true;
        }
        if (host->selection.resource) wl_data_source_send_cancelled(host->selection.resource);
        host->selection.set(source);
        for (auto* device : host->data_devices) if (host->owns(device)) host->offer_selection(device);
    }, destroy
};

const struct wl_data_device_manager_interface manager_methods = {
    [](wl_client* c, wl_resource* r, uint32_t id) {
        auto* source = wl_resource_create(c, &wl_data_source_interface, wl_resource_get_version(r), id);
        if (!source) { wl_client_post_no_memory(c); return; }
        auto* host = static_cast<Host*>(wl_resource_get_user_data(r));
        wl_resource_set_implementation(source, &source_methods, new Source{host, {}}, [](wl_resource* r) {
            auto* s = static_cast<Source*>(wl_resource_get_user_data(r));
            if (s->host->selection.resource == r) {
                s->host->selection.set(nullptr);
                for (auto* d : s->host->data_devices) if (s->host->owns(d)) wl_data_device_send_selection(d, nullptr);
            }
            delete s;
        });
    },
    [](wl_client* c, wl_resource* r, uint32_t id, wl_resource*) {
        auto* device = wl_resource_create(c, &wl_data_device_interface, wl_resource_get_version(r), id);
        if (!device) { wl_client_post_no_memory(c); return; }
        auto* host = static_cast<Host*>(wl_resource_get_user_data(r));
        host->data_devices.push_back(device);
        wl_resource_set_implementation(device, &device_methods, host, [](wl_resource* r) {
            std::erase(static_cast<Host*>(wl_resource_get_user_data(r))->data_devices, r);
        });
        if (host->owns(device)) host->offer_selection(device);
    }, destroy
};
}

void Host::offer_selection(wl_resource* device) {
    auto* source = selection.resource;
    if (!source) { wl_data_device_send_selection(device, nullptr); return; }
    auto* client = wl_resource_get_client(device);
    auto* resource = wl_resource_create(client, &wl_data_offer_interface, wl_resource_get_version(device), 0);
    if (!resource) { wl_client_post_no_memory(client); return; }
    auto* offer = new Offer{this, {}};
    offer->source.set(source);
    wl_resource_set_implementation(resource, &offer_methods, offer, [](wl_resource* r) {
        delete static_cast<Offer*>(wl_resource_get_user_data(r));
    });
    wl_data_device_send_data_offer(device, resource);
    for (const auto& type : static_cast<Source*>(wl_resource_get_user_data(source))->types)
        wl_data_offer_send_offer(resource, type.c_str());
    wl_data_device_send_selection(device, resource);
}

bool registerDataDevice(Host& host) {
    return wl_global_create(host.display, &wl_data_device_manager_interface, 3, &host,
        [](wl_client* c, void* data, uint32_t version, uint32_t id) {
            auto* r = wl_resource_create(c, &wl_data_device_manager_interface, version, id);
            if (r) wl_resource_set_implementation(r, &manager_methods, data, nullptr);
            else wl_client_post_no_memory(c);
        }) != nullptr;
}
}
