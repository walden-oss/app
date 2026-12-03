// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_session.h"
#include "text-input-v3-server.h"
#include "xdg-shell-server.h"

namespace walden::wayland {
void Host::resume_edits() {
    waiting_for_editor = false;
    std::deque<Input> batch;
    batch.swap(pending_edits);
    for (auto& edit : batch) input(std::move(edit));
}

void Host::input(Input event) {
    if (waiting_for_editor && (event.type == Input::Text ||
        (!pending_edits.empty() && (event.type == Input::Key || event.type == Input::Focus)))) {
        if (event.type == Input::Text && !pending_edits.empty()) {
            auto& last = pending_edits.back();
            if (last.type == Input::Text && last.window_id == event.window_id && last.action == event.action &&
                (event.action != 0 || last.text.size() + event.text.size() <= Input::max_text_bytes)) {
                if (event.action == 0) last.text += event.text;
                else last.text = std::move(event.text);
                return;
            }
        }
        pending_edits.push_back(std::move(event));
        return;
    }
    if (event.type == Input::Stop) { wl_display_terminate(display); return; }
    if (event.type == Input::Telemetry) { set_telemetry(event.action != 0, event.code != 0); return; }
    if (event.type == Input::Vsync) {
        if (!frame_scheduled || frame_sequence != event.sequence) return;
        wl_event_source_timer_update(frame_source, 0);
        const auto tick = Clock::time_point(std::chrono::nanoseconds(event.frame_time));
        if (next_vsync_due != Clock::time_point{} && tick + std::chrono::microseconds(300) < next_vsync_due) {
            frame_scheduled = false;
            schedule();
            return;
        }
        // Preserve the target phase when the requested cadence is fractional on this panel.
        if (next_vsync_due == Clock::time_point{} || tick - next_vsync_due >= frame_interval) next_vsync_due = tick;
        next_vsync_due += frame_interval;
        const auto deadline = Clock::time_point(std::chrono::nanoseconds(event.deadline));
        frame(Clock::now() < deadline ? event.vsync_id : 0);
        return;
    }
    if (event.window_id) {
        auto it = windows.find(event.window_id);
        if (it == windows.end()) {
            if (event.detached) event.detached->set_value();
            return;
        }
        auto* s = it->second;
        if (event.type == Input::Output) {
            window_output(*s, event);
            if (event.detached) event.detached->set_value();
            return;
        }
        if (event.type == Input::Visibility) {
            s->window->visible = event.action != 0;
            if (s->window->visible && s->window->target.window) schedule();
            return;
        }
        if (event.type == Input::Close) {
            if (s->popup) xdg_popup_send_popup_done(s->popup);
            else if (s->toplevel) xdg_toplevel_send_close(s->toplevel);
            return;
        }
        if (event.type == Input::Focus) {
            if (event.action) focus(s);
            else if (s == shown) focus(nullptr);
            return;
        }
        if (event.type == Input::Pointer || event.type == Input::Touch) {
            while (s->subsurface && s->parent.resource && !s->accepts(event.x, event.y)) {
                event.x += s->window->x;
                event.y += s->window->y;
                s = surface_of(s->parent.resource);
                if (!s || !s->window) return;
            }
            pointer_source = event.window_id;
            pointer_target = s->accepts(event.x, event.y) ? s->window->id : 0;
            if (!pointer_target) return;
        } else if (event.window_id == pointer_source &&
            (event.type == Input::Button || event.type == Input::Axis || event.type == Input::AxisStop || event.type == Input::Cancel)) {
            auto target = windows.find(pointer_target);
            if (target == windows.end()) return;
            s = target->second;
        }
        if (event.type == Input::Cancel && shown != s) return;
        focus(s);
    }
    if (event.type == Input::Output) {
        change_output(event);
        if (event.detached) event.detached->set_value();
        return;
    }
    if (!shown) return;
    if (event.type == Input::Text) {
        for (auto* editor : editors) if (editor->enabled && owns(editor->resource)) {
            auto* r = editor->resource;
            if (event.action == 0) {
                zwp_text_input_v3_send_preedit_string(r, nullptr, 0, 0);
                if (!event.text.empty()) zwp_text_input_v3_send_commit_string(r, event.text.c_str());
            } else {
                const int32_t cursor = event.text.size();
                zwp_text_input_v3_send_preedit_string(r, event.text.empty() ? nullptr : event.text.c_str(), cursor, cursor);
            }
            zwp_text_input_v3_send_done(r, editor->commits);
            if (!text_timer) text_timer = wl_event_loop_add_timer(loop, [](void* data) {
                static_cast<Host*>(data)->resume_edits();
                return 0;
            }, this);
            // Clients may update their text-input serial after applying a batch.
            waiting_for_editor = text_timer && wl_event_source_timer_update(text_timer, 40) == 0;
        }
        return;
    }
    uint32_t tick = serial(), when = timestamp();
    auto x = wl_fixed_from_double(event.x), y = wl_fixed_from_double(event.y);
    if (event.type == Input::Cancel) {
        auto pressed = keys;
        for (auto key : pressed) input({Input::Key, 1, static_cast<int>(key), 0, 0});
    }
    if (event.type == Input::Key) {
        if (event.action == 0) {
            if (!keys.insert(event.code).second) return;
            if (event.code == 58) caps = !caps;
        } else if (!keys.erase(event.code)) return;
    } else if (event.type == Input::Pointer) {
        cursor_x = event.x;
        cursor_y = event.y;
    } else if (event.type == Input::Button && event.code == 272) {
        button_down = event.action == 0;
    } else if (event.type == Input::Touch) {
        if (event.action == 0) touches.insert(event.code);
        else if (event.action == 1) touches.erase(event.code);
    }
    for (auto* device : seats) {
        auto* r = device->resource;
        if (!owns(r)) continue;
        if (device->kind == Input::Key && event.type == Input::Key) {
            wl_keyboard_send_key(r, tick, when, event.code,
                event.action == 0 ? WL_KEYBOARD_KEY_STATE_PRESSED : WL_KEYBOARD_KEY_STATE_RELEASED);
            modifiers(r, tick);
        }
        if (device->kind == Input::Pointer) {
            if (event.type == Input::Pointer) wl_pointer_send_motion(r, when, x, y);
            else if (event.type == Input::Button) wl_pointer_send_button(r, tick, when, event.code,
                event.action == 0 ? WL_POINTER_BUTTON_STATE_PRESSED : WL_POINTER_BUTTON_STATE_RELEASED);
            else if (event.type == Input::Axis) {
                if (wl_resource_get_version(r) >= WL_POINTER_AXIS_SOURCE_SINCE_VERSION)
                    wl_pointer_send_axis_source(r, event.code == 1 ? WL_POINTER_AXIS_SOURCE_FINGER : WL_POINTER_AXIS_SOURCE_WHEEL);
                if (event.x) wl_pointer_send_axis(r, when, WL_POINTER_AXIS_HORIZONTAL_SCROLL, x);
                if (event.y) wl_pointer_send_axis(r, when, WL_POINTER_AXIS_VERTICAL_SCROLL, y);
            } else if (event.type == Input::AxisStop) {
                if (wl_resource_get_version(r) >= WL_POINTER_AXIS_STOP_SINCE_VERSION) {
                    wl_pointer_send_axis_stop(r, when, WL_POINTER_AXIS_HORIZONTAL_SCROLL);
                    wl_pointer_send_axis_stop(r, when, WL_POINTER_AXIS_VERTICAL_SCROLL);
                }
            } else if (event.type != Input::Cancel) continue;
            if (event.type == Input::Cancel && button_down)
                wl_pointer_send_button(r, tick, when, 272, WL_POINTER_BUTTON_STATE_RELEASED);
            if (wl_resource_get_version(r) >= WL_POINTER_FRAME_SINCE_VERSION) wl_pointer_send_frame(r);
        }
        if (device->kind == Input::Touch) {
            if (event.type == Input::Cancel) wl_touch_send_cancel(r);
            else if (event.type != Input::Touch) continue;
            else if (event.action == 0) wl_touch_send_down(r, tick, when, shown->resource, event.code, x, y);
            else if (event.action == 1) wl_touch_send_up(r, tick, when, event.code);
            else wl_touch_send_motion(r, when, event.code, x, y);
            if (event.type != Input::Cancel) wl_touch_send_frame(r);
        }
    }
    if (event.type == Input::Cancel) { touches.clear(); button_down = false; }
}
}
