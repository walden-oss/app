// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_session.h"
#include "viewporter-server.h"
#include "fractional-scale-server.h"
#include <cmath>

namespace walden::wayland {
namespace {
void destroy(wl_client*, wl_resource* r) { wl_resource_destroy(r); }

Surface* viewport_surface(wl_resource* r) {
    auto* s = surface_of(r);
    if (!s) wl_resource_post_error(r, WP_VIEWPORT_ERROR_NO_SURFACE, "Surface was destroyed");
    return s;
}

const struct wp_viewport_interface viewport_methods = {
    destroy,
    [](wl_client*, wl_resource* r, wl_fixed_t x, wl_fixed_t y, wl_fixed_t width, wl_fixed_t height) {
        auto* s = viewport_surface(r);
        if (!s) return;
        if (!(x == -256 && y == -256 && width == -256 && height == -256) &&
            (x < 0 || y < 0 || width <= 0 || height <= 0)) {
            wl_resource_post_error(r, WP_VIEWPORT_ERROR_BAD_VALUE, "Invalid source rectangle"); return;
        }
        auto& v = s->pendingView;
        v.x = x; v.y = y; v.width = width; v.height = height;
    },
    [](wl_client*, wl_resource* r, int32_t width, int32_t height) {
        auto* s = viewport_surface(r);
        if (!s) return;
        if (!(width == -1 && height == -1) && (width <= 0 || height <= 0)) {
            wl_resource_post_error(r, WP_VIEWPORT_ERROR_BAD_VALUE, "Invalid destination size"); return;
        }
        s->pendingView.dstWidth = width;
        s->pendingView.dstHeight = height;
    }
};

const struct wp_viewporter_interface viewporter = {
    destroy, [](wl_client* c, wl_resource* manager, uint32_t id, wl_resource* surface) {
        auto* s = surface_of(surface);
        if (s->viewport) {
            wl_resource_post_error(manager, WP_VIEWPORTER_ERROR_VIEWPORT_EXISTS, "Surface already has a viewport"); return;
        }
        auto* r = wl_resource_create(c, &wp_viewport_interface, 1, id);
        if (!r) { wl_client_post_no_memory(c); return; }
        s->viewport = r;
        wl_resource_set_implementation(r, &viewport_methods, s, [](wl_resource* r) {
            if (auto* s = surface_of(r)) {
                s->viewport = nullptr;
                auto& v = s->pendingView;
                v.x = v.y = 0; v.width = v.height = -256; v.dstWidth = v.dstHeight = -1;
            }
        });
    }
};

const struct wp_fractional_scale_v1_interface fraction_methods = {destroy};
const struct wp_fractional_scale_manager_v1_interface fractions = {
    destroy, [](wl_client* c, wl_resource* manager, uint32_t id, wl_resource* surface) {
        auto* s = surface_of(surface);
        if (s->fraction) {
            wl_resource_post_error(manager, WP_FRACTIONAL_SCALE_MANAGER_V1_ERROR_FRACTIONAL_SCALE_EXISTS,
                "Surface already has a fractional scale object"); return;
        }
        auto* r = wl_resource_create(c, &wp_fractional_scale_v1_interface, 1, id);
        if (!r) { wl_client_post_no_memory(c); return; }
        s->fraction = r;
        wl_resource_set_implementation(r, &fraction_methods, s, [](wl_resource* r) {
            if (auto* s = surface_of(r)) s->fraction = nullptr;
        });
        wp_fractional_scale_v1_send_preferred_scale(r, (s->host->scale_percent * 120 + 50) / 100);
    }
};

template<const wl_interface* Interface, const auto* Methods>
void bind(wl_client* c, void*, uint32_t v, uint32_t id) {
    auto* r = wl_resource_create(c, Interface, v, id);
    if (r) wl_resource_set_implementation(r, Methods, nullptr, nullptr);
    else wl_client_post_no_memory(c);
}
}

bool registerViewports(Host& host) {
    return wl_global_create(host.display, &wp_viewporter_interface, 1, nullptr,
        bind<&wp_viewporter_interface, &viewporter>) && wl_global_create(host.display, &wp_fractional_scale_manager_v1_interface,
        1, nullptr, bind<&wp_fractional_scale_manager_v1_interface, &fractions>);
}

bool Surface::resolve_view(int width, int height) {
    const auto& v = pendingView;
    const bool swapped = v.transform & 1;
    const double tw = swapped ? height : width, th = swapped ? width : height;
    const bool cropped = v.width > 0;
    const double left = cropped ? wl_fixed_to_double(v.x) * v.scale : 0;
    const double top = cropped ? wl_fixed_to_double(v.y) * v.scale : 0;
    const double right = cropped ? left + wl_fixed_to_double(v.width) * v.scale : tw;
    const double bottom = cropped ? top + wl_fixed_to_double(v.height) * v.scale : th;
    if (cropped && viewport && (right > tw || bottom > th)) {
        wl_resource_post_error(viewport, WP_VIEWPORT_ERROR_OUT_OF_BUFFER, "Source exceeds the buffer"); return false;
    }
    if (cropped && viewport && v.dstWidth < 0 && ((v.width | v.height) & 255)) {
        wl_resource_post_error(viewport, WP_VIEWPORT_ERROR_BAD_SIZE, "Fractional source needs a destination"); return false;
    }
    contentWidth = v.dstWidth > 0 ? v.dstWidth : std::max(1, int(std::round((right - left) / v.scale)));
    contentHeight = v.dstHeight > 0 ? v.dstHeight : std::max(1, int(std::round((bottom - top) / v.scale)));
    // Map the source rectangle from surface orientation back into buffer pixels.
    auto point = [&](double x, double y) -> std::pair<double, double> {
        if (v.transform & 4) x = tw - x;
        switch (v.transform & 3) {
            case 1: return {width - y, x};
            case 2: return {width - x, height - y};
            case 3: return {y, height - x};
            default: return {x, y};
        }
    };
    auto [x1, y1] = point(left, top);
    auto [x2, y2] = point(right, bottom);
    crop.rect = {int(std::floor(std::min(x1,x2))), int(std::floor(std::min(y1,y2))),
        int(std::ceil(std::max(x1,x2))), int(std::ceil(std::max(y1,y2)))};
    // Android rotates clockwise. Wayland describes the inverse buffer transform.
    constexpr int transforms[]{0, 7, 3, 4, 1, 5, 2, 6};
    crop.transform = transforms[v.transform];
    return true;
}
}
