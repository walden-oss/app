// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_session.h"
#include <cstring>
#include "xdg-shell-server.h"
#include "xdg-decoration-server.h"
#include "text-input-v3-server.h"

namespace walden::wayland {
namespace {
void destroy(wl_client*, wl_resource* r) { wl_resource_destroy(r); }
void ignore(wl_client*, wl_resource*) {}
void ignore_size(wl_client*, wl_resource*, int32_t, int32_t) {}
void ignore_serial(wl_client*, wl_resource*, uint32_t) {}
void ignore_surface(wl_client*, wl_resource*, wl_resource*) {}

jbyteArray bytes(JNIEnv* env, const std::string& value) {
    auto result = env->NewByteArray(value.size());
    if (result) env->SetByteArrayRegion(result, 0, value.size(), reinterpret_cast<const jbyte*>(value.data()));
    return result;
}

void notify(Host& host, Window& w, int parent, bool popup, int x = 0, int y = 0) {
    auto* env = host.callback_env;
    auto title = bytes(env, w.title), app = bytes(env, w.app_id);
    env->CallVoidMethod(host.callback_view, host.window_changed, w.id, parent, x, y,
        w.width, w.height, static_cast<jboolean>(popup), title, app);
    env->DeleteLocalRef(title);
    env->DeleteLocalRef(app);
}

struct Positioner {
    int width = 0, height = 0, x = 0, y = 0, rect_w = 0, rect_h = 0, dx = 0, dy = 0;
    uint32_t anchor = 0, gravity = 0, adjustments = 0;
};

Positioner& position(wl_resource* r) { return *static_cast<Positioner*>(wl_resource_get_user_data(r)); }

const struct xdg_positioner_interface positioner_methods = {
    destroy,
    [](wl_client*, wl_resource* r, int w, int h) { position(r).width = w; position(r).height = h; },
    [](wl_client*, wl_resource* r, int x, int y, int w, int h) {
        auto& p = position(r); p.x = x; p.y = y; p.rect_w = w; p.rect_h = h;
    },
    [](wl_client*, wl_resource* r, uint32_t a) { position(r).anchor = a; },
    [](wl_client*, wl_resource* r, uint32_t g) { position(r).gravity = g; },
    [](wl_client*, wl_resource* r, uint32_t c) { position(r).adjustments = c; },
    [](wl_client*, wl_resource* r, int x, int y) { position(r).dx = x; position(r).dy = y; },
    ignore, ignore_size, ignore_serial
};

int direction(uint32_t edge, bool horizontal) {
    switch (edge) {
        case XDG_POSITIONER_ANCHOR_TOP: return horizontal ? 0 : -1;
        case XDG_POSITIONER_ANCHOR_BOTTOM: return horizontal ? 0 : 1;
        case XDG_POSITIONER_ANCHOR_LEFT: return horizontal ? -1 : 0;
        case XDG_POSITIONER_ANCHOR_RIGHT: return horizontal ? 1 : 0;
        case XDG_POSITIONER_ANCHOR_TOP_LEFT: return -1;
        case XDG_POSITIONER_ANCHOR_BOTTOM_RIGHT: return 1;
        case XDG_POSITIONER_ANCHOR_TOP_RIGHT: return horizontal ? 1 : -1;
        case XDG_POSITIONER_ANCHOR_BOTTOM_LEFT: return horizontal ? -1 : 1;
        default: return 0;
    }
}

int coordinate(int origin, int extent, int length, int offset, int anchor, int gravity,
               int bound, bool flip, bool slide) {
    auto place = [&](int sign) -> int64_t {
        return static_cast<int64_t>(origin) + offset + static_cast<int64_t>(extent) * (1 + anchor * sign) / 2
            - static_cast<int64_t>(length) * (1 - gravity * sign) / 2;
    };
    auto at = place(1);
    if (flip && (at < 0 || at + length > bound)) {
        const auto other = place(-1);
        if (other >= 0 && other + length <= bound) at = other;
    }
    if (slide) at = std::clamp<int64_t>(at, 0, std::max(0, bound - length));
    return std::clamp<int64_t>(at, -32768, 32767);
}

void place(Surface& s, const Positioner& p) {
    auto* parent = s.parent.resource ? surface_of(s.parent.resource) : nullptr;
    if (!parent || !parent->window || !s.window) return;
    auto& w = *s.window;
    int width = parent->window->width, height = parent->window->height;
    w.width = std::clamp(p.width, 1, 8192);
    w.height = std::clamp(p.height, 1, 8192);
    if (width > 0 && (p.adjustments & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_RESIZE_X)) w.width = std::min(w.width, width);
    if (height > 0 && (p.adjustments & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_RESIZE_Y)) w.height = std::min(w.height, height);
    w.x = coordinate(p.x, p.rect_w, w.width, p.dx, direction(p.anchor, true), direction(p.gravity, true), width,
        p.adjustments & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_FLIP_X, p.adjustments & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_SLIDE_X);
    w.y = coordinate(p.y, p.rect_h, w.height, p.dy, direction(p.anchor, false), direction(p.gravity, false), height,
        p.adjustments & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_FLIP_Y, p.adjustments & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_SLIDE_Y);
}

const struct xdg_popup_interface popup_methods = {
    destroy, [](wl_client*, wl_resource*, wl_resource*, uint32_t) {},
    [](wl_client*, wl_resource* r, wl_resource* pos, uint32_t token) {
        auto* s = surface_of(r);
        if (!s || !s->window) return;
        place(*s, position(pos));
        xdg_popup_send_repositioned(r, token);
        s->host->configure(*s);
        if (s->window->published) s->host->publish_window(*s);
    }
};

void adjust_fullscreen(wl_client*, wl_resource* r, wl_resource*) {
    if (auto* s = surface_of(r); s && s->configure) s->host->configure(*s);
}
void adjust_toplevel(wl_client* c, wl_resource* r) { adjust_fullscreen(c, r, nullptr); }

template<std::string Window::*field>
void set_label(wl_client*, wl_resource* r, const char* text) {
    auto* s = surface_of(r);
    if (!s || !s->window) return;
    auto& value = s->window.get()->*field;
    if (value == text) return;
    value.assign(text, strnlen(text, 1024));
    if (s->window->published) s->host->publish_window(*s);
}

void decoration_mode(wl_client*, wl_resource* r) {
    auto* s = surface_of(r);
    if (!s) return;
    zxdg_toplevel_decoration_v1_send_configure(r, ZXDG_TOPLEVEL_DECORATION_V1_MODE_SERVER_SIDE);
    if (s->configure) s->host->configure(*s);
}

const struct zxdg_toplevel_decoration_v1_interface decoration_methods = {
    destroy, [](wl_client* c, wl_resource* r, uint32_t) { decoration_mode(c, r); }, decoration_mode
};

const struct zxdg_decoration_manager_v1_interface decorations = {
    destroy, [](wl_client* c, wl_resource* manager, uint32_t id, wl_resource* top) {
        auto* s = surface_of(top);
        auto* r = wl_resource_create(c, &zxdg_toplevel_decoration_v1_interface, wl_resource_get_version(manager), id);
        if (!r) { wl_client_post_no_memory(c); return; }
        if (!s || s->decoration) {
            wl_resource_post_error(r, ZXDG_TOPLEVEL_DECORATION_V1_ERROR_ALREADY_CONSTRUCTED, "Duplicate decoration");
            return;
        }
        if (s->pending.resource || (s->window && s->window->published)) {
            wl_resource_post_error(r, ZXDG_TOPLEVEL_DECORATION_V1_ERROR_UNCONFIGURED_BUFFER, "Surface already mapped");
            return;
        }
        s->decoration = r;
        wl_resource_set_implementation(r, &decoration_methods, s, [](wl_resource* r) {
            if (auto* s = surface_of(r)) s->decoration = nullptr;
        });
        decoration_mode(c, r);
    }
};

const struct xdg_toplevel_interface top_methods = {
    [](wl_client* c, wl_resource* r) {
        auto* s = surface_of(r);
        if (s && s->decoration)
            wl_resource_post_error(s->decoration, ZXDG_TOPLEVEL_DECORATION_V1_ERROR_ORPHANED, "Destroy decoration first");
        else destroy(c, r);
    }, ignore_surface, set_label<&Window::title>, set_label<&Window::app_id>,
    [](wl_client*, wl_resource*, wl_resource*, uint32_t, int32_t, int32_t) {},
    [](wl_client*, wl_resource*, wl_resource*, uint32_t) {},
    [](wl_client*, wl_resource*, wl_resource*, uint32_t, uint32_t) {},
    ignore_size, ignore_size, adjust_toplevel, adjust_toplevel, adjust_fullscreen, adjust_toplevel, ignore
};

const struct xdg_surface_interface shell_methods = {
    destroy,
    [](wl_client* c, wl_resource* r, uint32_t id) {
        auto* s = surface_of(r);
        if (!s || s->toplevel || s->popup) {
            wl_resource_post_error(r, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, "Surface already has a role"); return;
        }
        s->toplevel = wl_resource_create(c, &xdg_toplevel_interface, wl_resource_get_version(r), id);
        if (!s->toplevel) { wl_client_post_no_memory(c); return; }
        s->host->create_window(*s);
        wl_resource_set_implementation(s->toplevel, &top_methods, s, [](wl_resource* role) {
            if (auto* s = surface_of(role)) { s->host->remove_window(*s); s->toplevel = nullptr; }
        });
    },
    [](wl_client* c, wl_resource* r, uint32_t id, wl_resource* parent, wl_resource* pos) {
        auto* s = surface_of(r);
        auto* owner = parent ? surface_of(parent) : nullptr;
        if (!s || s->toplevel || s->popup || !s->host->window_changed || !owner || !owner->window) {
            wl_resource_post_error(r, XDG_WM_BASE_ERROR_INVALID_POPUP_PARENT, "Invalid popup parent"); return;
        }
        s->popup = wl_resource_create(c, &xdg_popup_interface, wl_resource_get_version(r), id);
        if (!s->popup) { wl_client_post_no_memory(c); return; }
        s->parent.set(owner->resource);
        s->host->create_window(*s);
        place(*s, position(pos));
        wl_resource_set_implementation(s->popup, &popup_methods, s, [](wl_resource* role) {
            if (auto* s = surface_of(role)) { s->host->remove_window(*s); s->popup = nullptr; s->parent.set(nullptr); }
        });
    },
    [](wl_client*, wl_resource* r, int x, int y, int, int) {
        if (auto* s = surface_of(r); s && s->window) { s->window->geometry_x = x; s->window->geometry_y = y; }
    },
    [](wl_client*, wl_resource* r, uint32_t serial) {
        auto* s = surface_of(r);
        if (!s) return;
        auto& pending = s->outstanding_configures;
        auto it = std::find(pending.begin(), pending.end(), serial);
        if (it == pending.end()) {
            wl_resource_post_error(r, XDG_SURFACE_ERROR_INVALID_SERIAL, "Unknown configure serial %u", serial);
            return;
        }
        pending.erase(pending.begin(), std::next(it));
        s->acknowledged = true;
    }
};

const struct xdg_wm_base_interface wm_methods = {
    destroy,
    [](wl_client* c, wl_resource* r, uint32_t id) {
        auto* pos = wl_resource_create(c, &xdg_positioner_interface, wl_resource_get_version(r), id);
        if (!pos) { wl_client_post_no_memory(c); return; }
        wl_resource_set_implementation(pos, &positioner_methods, new Positioner(), [](wl_resource* r) { delete &position(r); });
    },
    [](wl_client* c, wl_resource* r, uint32_t id, wl_resource* target) {
        auto* s = surface_of(target);
        if (!s || s->shell || s->subsurface) {
            wl_resource_post_error(r, XDG_WM_BASE_ERROR_ROLE, "Surface already has a shell"); return;
        }
        s->shell = wl_resource_create(c, &xdg_surface_interface, wl_resource_get_version(r), id);
        if (!s->shell) { wl_client_post_no_memory(c); return; }
        wl_resource_set_implementation(s->shell, &shell_methods, s, [](wl_resource* role) {
            if (auto* s = surface_of(role)) s->shell = nullptr;
        });
    }, ignore_serial
};
}

bool registerDecorations(Host& host) {
    return wl_global_create(host.display, &zxdg_decoration_manager_v1_interface, 1, &host,
        [](wl_client* c, void*, uint32_t v, uint32_t id) {
            auto* r = wl_resource_create(c, &zxdg_decoration_manager_v1_interface, v, id);
            if (r) wl_resource_set_implementation(r, &decorations, nullptr, nullptr);
            else wl_client_post_no_memory(c);
        }) != nullptr;
}

void bind_shell(wl_client* c, void* data, uint32_t version, uint32_t id) {
    auto* r = wl_resource_create(c, &xdg_wm_base_interface, version, id);
    if (!r) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(r, &wm_methods, data, nullptr);
}

void Host::create_window(Surface& s) {
    if (!window_changed || s.window) return;
    s.window = std::make_unique<Window>(++next_window);
    windows.emplace(next_window, &s);
    s.window->target.vectorized = target.vectorized;
    s.window->target.transparent = s.parent.resource != nullptr;
    s.window->target.fitBuffer = true;
}

void Host::publish_window(Surface& s) {
    auto& w = *s.window;
    auto* parent = s.parent.resource ? surface_of(s.parent.resource) : nullptr;
    if (!window_changed || (!s.toplevel && (!parent || !parent->window))) return;
    if (!w.published) {
        w.published = true;
        for (auto* r : outputs) if (wl_resource_get_client(r) == wl_resource_get_client(s.resource))
            wl_surface_send_enter(s.resource, r);
    }
    const bool popup = s.popup != nullptr;
    const auto* owner = parent ? parent->window.get() : nullptr;
    const int dx = popup && owner ? owner->geometry_x - w.geometry_x : 0;
    const int dy = popup && owner ? owner->geometry_y - w.geometry_y : 0;
    notify(*this, w, owner ? owner->id : 0, popup, w.x + dx, w.y + dy);
}

void Host::remove_window(Surface& s) {
    if (!s.window) return;
    forget(s);
    if (window_changed && s.window->published) notify(*this, *s.window, -1, false);
    windows.erase(s.window->id);
    s.window.reset();
}

void Host::focus(Surface* s) {
    if (s == shown) return;
    if (shown) { input({Input::Cancel, 0, 0, 0, 0}); forget(*shown); }
    shown = s;
    if (!s) return;
    for (auto* d : seats) if (owns(d->resource)) enter(*d);
    for (auto* d : data_devices) if (owns(d)) offer_selection(d);
    for (auto* editor : editors) if (owns(editor->resource)) zwp_text_input_v3_send_enter(editor->resource, s->resource);
}

void Host::window_output(Surface& s, Input& output) {
    auto& w = *s.window;
    const bool attached = output.window != nullptr;
    const bool resize = attached && (w.target.targetWidth != output.action || w.target.targetHeight != output.code);
    if (!resize && w.target.window.get() == output.window.get() &&
        (!w.layer || (w.layer->width == output.x && w.layer->height == output.y))) return;
    if (ahb) {
        if (!w.layer) {
            w.layer = std::make_shared<WaylandLayer>();
            w.layer->opaque = !w.target.transparent;
        }
        w.layer->set(output.window.get(), output.x, output.y, resize);
    }
    w.target.set(std::move(output.window), output.action, output.code, hz);
    if (attached) {
        if (s.toplevel) {
            if (!windows.empty() && windows.begin()->second == &s && (width != output.action || height != output.code)) {
                width = output.action;
                height = output.code;
                for (auto* r : outputs) {
                    send_mode(r);
                    if (wl_resource_get_version(r) >= WL_OUTPUT_DONE_SINCE_VERSION) wl_output_send_done(r);
                }
            }
            const int next_width = logical(output.action), next_height = logical(output.code);
            if (w.width != next_width || w.height != next_height) {
                w.width = next_width;
                w.height = next_height;
                configure(s);
            }
        }
        schedule();
    }
}
}
