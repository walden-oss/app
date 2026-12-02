// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_session.h"
#include "xdg-shell-server.h"
#include "text-input-v3-server.h"
#include <sys/mman.h>
#include <cstring>

namespace walden::wayland {
namespace {
void destroy(wl_client*, wl_resource* resource) { wl_resource_destroy(resource); }
void no_request(wl_client*, wl_resource*) {}
void no_region(wl_client*, wl_resource*, int32_t, int32_t, int32_t, int32_t) {}
void no_string(wl_client*, wl_resource*, const char*) {}
void no_size(wl_client*, wl_resource*, int32_t, int32_t) {}
void no_surface(wl_client*, wl_resource*, wl_resource*) {}
void no_serial(wl_client*, wl_resource*, uint32_t) {}

}

void drop_callback(wl_resource* r) {
    auto* callback = static_cast<FrameCallback*>(wl_resource_get_user_data(r));
    wl_list_remove(&callback->link);
    delete callback;
}
void finish_callbacks(wl_list& list, bool send) {
    while (!wl_list_empty(&list)) {
        FrameCallback* callback = wl_container_of(list.next, callback, link);
        if (send) wl_callback_send_done(callback->resource, timestamp());
        wl_resource_destroy(callback->resource);
    }
}
Surface::~Surface() {
    host->forget(*this);
    finish_callbacks(pending_callbacks, false);
    finish_callbacks(active_callbacks, false);
    if (shell) wl_resource_set_user_data(shell, nullptr);
    if (toplevel) wl_resource_set_user_data(toplevel, nullptr);
    if (subsurface) wl_resource_set_user_data(subsurface, nullptr);
}
Surface* surface_of(wl_resource* resource) {
    return static_cast<Surface*>(wl_resource_get_user_data(resource));
}

const struct wl_surface_interface surface_methods = {
    .destroy = destroy,
    .attach = [](wl_client*, wl_resource* r, wl_resource* buffer, int32_t, int32_t) {
        auto* surface = surface_of(r);
        surface->attached = true;
        surface->pending.set(buffer);
    },
    .damage = [](wl_client*, wl_resource* r, int32_t x, int32_t y, int32_t w, int32_t h) {
        surface_of(r)->pendingSurfaceDamage.add(x, y, w, h);
    },
    .frame = [](wl_client* client, wl_resource* r, uint32_t id) {
        auto* callback = wl_resource_create(client, &wl_callback_interface, 1, id);
        if (!callback) { wl_client_post_no_memory(client); return; }
        auto* data = new FrameCallback{{}, callback};
        wl_list_insert(surface_of(r)->pending_callbacks.prev, &data->link);
        wl_resource_set_implementation(callback, nullptr, data, drop_callback);
    },
    .set_opaque_region = no_surface,
    .set_input_region = no_surface,
    .commit = [](wl_client*, wl_resource* r) {
        auto* surface = surface_of(r);
        surface->host->commit(*surface);
    },
    .set_buffer_transform = [](wl_client*, wl_resource* r, int32_t transform) {
        auto* surface = surface_of(r);
        if (surface->bufferTransform != transform) surface->pendingDamage.full = true;
        surface->bufferTransform = transform;
    },
    .set_buffer_scale = [](wl_client*, wl_resource* r, int32_t scale) {
        auto* surface = surface_of(r);
        if (surface->bufferScale != scale) surface->pendingDamage.full = true;
        surface->bufferScale = scale;
    },
    .damage_buffer = [](wl_client*, wl_resource* r, int32_t x, int32_t y, int32_t w, int32_t h) {
        surface_of(r)->pendingDamage.add(x, y, w, h);
    },
    .offset = no_size,
    .get_release = nullptr,
};

const struct wl_region_interface region_methods = {destroy, no_region, no_region};
const struct wl_compositor_interface compositor_methods = {
    [](wl_client* client, wl_resource* parent, uint32_t id) {
        auto* resource = wl_resource_create(client, &wl_surface_interface, wl_resource_get_version(parent), id);
        if (!resource) { wl_client_post_no_memory(client); return; }
        auto* host = static_cast<Host*>(wl_resource_get_user_data(parent));
        wl_resource_set_implementation(resource, &surface_methods, new Surface(host, resource),
            [](wl_resource* r) { delete surface_of(r); });
    },
    [](wl_client* client, wl_resource*, uint32_t id) {
        auto* resource = wl_resource_create(client, &wl_region_interface, 1, id);
        if (!resource) { wl_client_post_no_memory(client); return; }
        wl_resource_set_implementation(resource, &region_methods, nullptr, nullptr);
    },
    destroy
};

const struct wl_subsurface_interface subsurface_methods = {
    destroy, no_size, no_surface, no_surface, no_request, no_request
};

const struct wl_subcompositor_interface subcompositor_methods = {
    destroy,
    [](wl_client* client, wl_resource* resource, uint32_t id, wl_resource* child, wl_resource* parent) {
        auto* surface = surface_of(child);
        bool cycle = false;
        for (auto* entry = parent; entry && !cycle; entry = surface_of(entry)->parent.resource)
            cycle = entry == child;
        if (!surface || surface->shell || surface->subsurface || cycle) {
            wl_resource_post_error(resource, WL_SUBCOMPOSITOR_ERROR_BAD_SURFACE, "Invalid subsurface role");
            return;
        }
        auto* role = wl_resource_create(client, &wl_subsurface_interface, 1, id);
        if (!role) { wl_client_post_no_memory(client); return; }
        surface->parent.set(parent);
        surface->subsurface = role;
        wl_resource_set_implementation(role, &subsurface_methods, surface, [](wl_resource* r) {
            if (auto* surface = surface_of(r)) {
                surface->subsurface = nullptr;
                surface->parent.set(nullptr);
            }
        });
    }
};

void adjust_fullscreen(wl_client*, wl_resource* r, wl_resource*) {
    if (auto* surface = surface_of(r); surface && surface->configure)
        surface->host->configure(*surface);
}
void adjust_toplevel(wl_client* client, wl_resource* r) { adjust_fullscreen(client, r, nullptr); }
const struct xdg_toplevel_interface toplevel_methods = {
    destroy, no_surface, no_string, no_string,
    [](wl_client*, wl_resource*, wl_resource*, uint32_t, int32_t, int32_t) {},
    [](wl_client*, wl_resource*, wl_resource*, uint32_t) {},
    [](wl_client*, wl_resource*, wl_resource*, uint32_t, uint32_t) {},
    no_size, no_size, adjust_toplevel, adjust_toplevel, adjust_fullscreen, adjust_toplevel, no_request
};

const struct xdg_surface_interface shell_methods = {
    destroy,
    [](wl_client* client, wl_resource* parent, uint32_t id) {
        auto* surface = surface_of(parent);
        if (!surface || surface->toplevel) {
            wl_resource_post_error(parent, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, "Surface already has a role");
            return;
        }
        auto* r = wl_resource_create(client, &xdg_toplevel_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        surface->toplevel = r;
        wl_resource_set_implementation(r, &toplevel_methods, surface, [](wl_resource* resource) {
            if (auto* s = surface_of(resource)) s->toplevel = nullptr;
        });
    },
    [](wl_client*, wl_resource* parent, uint32_t, wl_resource*, wl_resource*) {
        wl_resource_post_error(parent, XDG_SURFACE_ERROR_NOT_CONSTRUCTED, "Use the guest compositor for popup windows");
    },
    no_region,
    [](wl_client*, wl_resource* r, uint32_t serial) {
        if (auto* surface = surface_of(r); surface && surface->configure == serial) surface->acknowledged = true;
    }
};

const struct xdg_wm_base_interface wm_methods = {
    destroy,
    [](wl_client*, wl_resource* r, uint32_t) { wl_resource_post_error(r, XDG_WM_BASE_ERROR_INVALID_POSITIONER, "Popups unavailable"); },
    [](wl_client* client, wl_resource* parent, uint32_t id, wl_resource* target) {
        auto* s = surface_of(target);
        if (!s || s->shell || s->subsurface) {
            wl_resource_post_error(parent, XDG_WM_BASE_ERROR_ROLE, "Surface already has a shell");
            return;
        }
        auto* r = wl_resource_create(client, &xdg_surface_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        s->shell = r;
        wl_resource_set_implementation(r, &shell_methods, s, [](wl_resource* resource) {
            if (auto* surface = surface_of(resource)) surface->shell = nullptr;
        });
    },
    no_serial
};

const struct wl_pointer_interface pointer_methods = {
    [](wl_client*, wl_resource*, uint32_t, wl_resource*, int32_t, int32_t) {}, destroy
};
const struct wl_keyboard_interface keyboard_methods = {destroy};
const struct wl_touch_interface touch_methods = {destroy};
const struct wl_output_interface output_methods = {destroy};

TextInput* editor_of(wl_resource* resource) {
    return static_cast<TextInput*>(wl_resource_get_user_data(resource));
}

const struct zwp_text_input_v3_interface text_methods = {
    destroy,
    [](wl_client*, wl_resource* r) { editor_of(r)->pending = 1; },
    [](wl_client*, wl_resource* r) { editor_of(r)->pending = 0; },
    [](wl_client*, wl_resource*, const char*, int32_t, int32_t) {},
    no_serial,
    [](wl_client*, wl_resource*, uint32_t, uint32_t) {},
    no_region,
    [](wl_client*, wl_resource* r) {
        auto* editor = editor_of(r);
        ++editor->commits;
        if (editor->pending >= 0) {
            editor->enabled = editor->pending && editor->host->owns(r);
            editor->pending = -1;
            editor->host->refresh_text();
        }
    }
};

const struct zwp_text_input_manager_v3_interface text_manager_methods = {
    destroy,
    [](wl_client* client, wl_resource* parent, uint32_t id, wl_resource*) {
        auto* host = static_cast<Host*>(wl_resource_get_user_data(parent));
        auto* r = wl_resource_create(client, &zwp_text_input_v3_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        auto* editor = new TextInput{host, r};
        host->editors.push_back(editor);
        wl_resource_set_implementation(r, &text_methods, editor, [](wl_resource* resource) {
            auto* editor = editor_of(resource);
            std::erase(editor->host->editors, editor);
            editor->host->refresh_text();
            delete editor;
        });
        if (host->owns(r)) zwp_text_input_v3_send_enter(r, host->shown->resource);
    }
};

const struct wl_seat_interface seat_methods = {
    [](wl_client* c, wl_resource* r, uint32_t id) {
        static_cast<Host*>(wl_resource_get_user_data(r))->create_device(c, r, id, wl_pointer_interface, &pointer_methods, Input::Pointer);
    },
    [](wl_client* c, wl_resource* r, uint32_t id) {
        static_cast<Host*>(wl_resource_get_user_data(r))->create_device(c, r, id, wl_keyboard_interface, &keyboard_methods, Input::Key);
    },
    [](wl_client* c, wl_resource* r, uint32_t id) {
        static_cast<Host*>(wl_resource_get_user_data(r))->create_device(c, r, id, wl_touch_interface, &touch_methods, Input::Touch);
    },
    destroy
};

void Host::create_device(wl_client* client, wl_resource* seat, uint32_t id,
    const wl_interface& interface, const void* methods, Input::Type kind) {
    auto* resource = wl_resource_create(client, &interface, wl_resource_get_version(seat), id);
    if (!resource) { wl_client_post_no_memory(client); return; }
    auto* device = new SeatDevice{this, resource, kind};
    seats.push_back(device);
    wl_resource_set_implementation(resource, methods, device, [](wl_resource* r) {
        auto* device = static_cast<SeatDevice*>(wl_resource_get_user_data(r));
        std::erase(device->host->seats, device);
        delete device;
    });
    if (kind == Input::Key && !keymap.empty()) {
        int fd = memfd_create("workspace-keymap", MFD_CLOEXEC);
        if (fd < 0) { wl_client_post_no_memory(client); return; }
        const size_t length = keymap.size() + 1;
        if (write(fd, keymap.c_str(), length) != static_cast<ssize_t>(length)) {
            close(fd);
            wl_client_post_no_memory(client);
            return;
        }
        wl_keyboard_send_keymap(resource, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, fd, length);
        close(fd);
        if (wl_resource_get_version(resource) >= WL_KEYBOARD_REPEAT_INFO_SINCE_VERSION)
            wl_keyboard_send_repeat_info(resource, 35, 450);
    }
    if (owns(resource)) enter(*device);
}

void Host::modifiers(wl_resource* r, uint32_t tick) {
    uint32_t mask = 0;
    if (keys.contains(42) || keys.contains(54)) mask |= 1; // Shift
    if (keys.contains(29) || keys.contains(97)) mask |= 4; // Control
    if (keys.contains(56) || keys.contains(100)) mask |= 8; // Mod1
    if (keys.contains(125) || keys.contains(126)) mask |= 64; // Mod4
    wl_keyboard_send_modifiers(r, tick, mask, 0, caps ? 2u : 0u, 0);
}

void Host::enter(SeatDevice& device) {
    auto* r = device.resource;
    if (device.kind == Input::Key) {
        wl_array pressed;
        wl_array_init(&pressed);
        for (uint32_t key : keys) if (auto* p = static_cast<uint32_t*>(wl_array_add(&pressed, sizeof(key)))) *p = key;
        wl_keyboard_send_enter(r, serial(), shown->resource, &pressed);
        wl_array_release(&pressed);
        modifiers(r, serial());
    } else if (device.kind == Input::Pointer) {
        wl_pointer_send_enter(r, serial(), shown->resource, wl_fixed_from_double(cursor_x), wl_fixed_from_double(cursor_y));
        if (wl_resource_get_version(r) >= WL_POINTER_FRAME_SINCE_VERSION) wl_pointer_send_frame(r);
        pointer_inside = true;
    }
}

void Host::forget(Surface& surface) {
    if (shown != &surface) return;
    for (auto* seat : seats) if (owns(seat->resource)) {
        if (seat->kind == Input::Pointer && pointer_inside)
            wl_pointer_send_leave(seat->resource, serial(), surface.resource);
        if (seat->kind == Input::Key) wl_keyboard_send_leave(seat->resource, serial(), surface.resource);
        if (seat->kind == Input::Touch && !touches.empty()) wl_touch_send_cancel(seat->resource);
    }
    touches.clear();
    for (auto* editor : editors) if (owns(editor->resource)) {
        zwp_text_input_v3_send_leave(editor->resource, surface.resource);
        editor->enabled = false;
        editor->pending = -1;
    }
    pointer_inside = false;
    shown = nullptr;
    target.invalidate();
    refresh_text();
}

void Host::configure(Surface& surface) {
    if (!surface.toplevel || !surface.shell) return;
    uint32_t values[] = {XDG_TOPLEVEL_STATE_ACTIVATED, XDG_TOPLEVEL_STATE_FULLSCREEN};
    wl_array states{(fullscreen ? 2 : 1) * sizeof(uint32_t), sizeof(values), values};
    xdg_toplevel_send_configure(surface.toplevel, width, height, &states);
    surface.configure = serial();
    xdg_surface_send_configure(surface.shell, surface.configure);
}

void Host::send_mode(wl_resource* resource) {
    wl_output_send_mode(resource, WL_OUTPUT_MODE_CURRENT | WL_OUTPUT_MODE_PREFERRED, width, height, hz * 1000);
}

template <typename T>
void bind(wl_client* client, void* data, uint32_t version, uint32_t id,
    const wl_interface& interface, const T& methods) {
    auto* resource = wl_resource_create(client, &interface, version, id);
    if (!resource) { wl_client_post_no_memory(client); return; }
    wl_resource_set_implementation(resource, &methods, data, nullptr);
}

bool registerProtocols(Host& host) {
    return wl_global_create(host.display, &wl_compositor_interface, 4, &host, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, wl_compositor_interface, compositor_methods);
    }) && wl_global_create(host.display, &wl_subcompositor_interface, 1, &host, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, wl_subcompositor_interface, subcompositor_methods);
    }) && wl_global_create(host.display, &xdg_wm_base_interface, 1, &host, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, xdg_wm_base_interface, wm_methods);
    }) && wl_global_create(host.display, &zwp_text_input_manager_v3_interface, 1, &host, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, zwp_text_input_manager_v3_interface, text_manager_methods);
    }) && wl_global_create(host.display, &wl_seat_interface, 5, &host, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        auto* r = wl_resource_create(client, &wl_seat_interface, v, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        wl_resource_set_implementation(r, &seat_methods, data, nullptr);
        wl_seat_send_capabilities(r, WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_TOUCH);
        if (v >= WL_SEAT_NAME_SINCE_VERSION) wl_seat_send_name(r, "workspace");
    }) && wl_global_create(host.display, &wl_output_interface, 4, &host, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        auto* host = static_cast<Host*>(data);
        auto* r = wl_resource_create(client, &wl_output_interface, v, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        host->outputs.push_back(r);
        wl_resource_set_implementation(r, &output_methods, host, [](wl_resource* resource) {
            auto* owner = static_cast<Host*>(wl_resource_get_user_data(resource));
            std::erase(owner->outputs, resource);
        });
        wl_output_send_geometry(r, 0, 0, 0, 0, WL_OUTPUT_SUBPIXEL_UNKNOWN, "Android", "Workspace", WL_OUTPUT_TRANSFORM_NORMAL);
        host->send_mode(r);
        if (v >= WL_OUTPUT_SCALE_SINCE_VERSION) wl_output_send_scale(r, 1);
        if (v >= WL_OUTPUT_NAME_SINCE_VERSION) {
            wl_output_send_name(r, "ANDROID-1");
            wl_output_send_description(r, "Workspace nested output");
        }
        if (v >= WL_OUTPUT_DONE_SINCE_VERSION) wl_output_send_done(r);
        if (host->owns(r)) wl_surface_send_enter(host->shown->resource, r);
    });
}
}
