#include <jni.h>
#include <vterm.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <string_view>
#include <deque>
#include <string>
#include <vector>

namespace {
constexpr int rows = 25;
constexpr int columns = 100;
constexpr uint32_t default_fg = 0xffdce0ec;
constexpr uint32_t default_bg = 0xff242a3a;
constexpr int history_limit = 800;
constexpr int fields = 10;
constexpr int header = 10;

struct Terminal {
    VTerm *term = vterm_new(rows, columns);
    VTermScreen *screen = vterm_obtain_screen(term);
    std::deque<std::vector<VTermScreenCell>> history;
    std::string output;
    bool cursor_visible = true;
    bool cursor_blink = true;
    int cursor_shape = VTERM_PROP_CURSORSHAPE_BLOCK;
    uint32_t colors[3] = {default_fg, default_bg, default_fg};
    std::string osc;
    std::vector<jint> cells;
};

int push_line(int cols, const VTermScreenCell *cells, void *user) {
    auto &history = static_cast<Terminal *>(user)->history;
    if (history.size() == history_limit) history.pop_front();
    history.emplace_back(cells, cells + cols);
    return 1;
}

int pop_line(int cols, VTermScreenCell *cells, void *user) {
    auto &history = static_cast<Terminal *>(user)->history;
    if (history.empty()) return 0;
    auto &line = history.back();
    int count = std::min(cols, static_cast<int>(line.size()));
    std::copy_n(line.begin(), count, cells);
    for (int col = count; col < cols; ++col) {
        cells[col] = {};
        cells[col].width = 1;
        cells[col].fg.type = VTERM_COLOR_DEFAULT_FG;
        cells[col].bg.type = VTERM_COLOR_DEFAULT_BG;
    }
    history.pop_back();
    return 1;
}

int clear_history(void *user) {
    static_cast<Terminal *>(user)->history.clear();
    return 1;
}

int cursor(VTermPos, VTermPos, int visible, void *user) {
    static_cast<Terminal *>(user)->cursor_visible = visible;
    return 1;
}

int term_property(VTermProp property, VTermValue *value, void *user) {
    auto *state = static_cast<Terminal *>(user);
    switch (property) {
    case VTERM_PROP_CURSORVISIBLE: state->cursor_visible = value->boolean; break;
    case VTERM_PROP_CURSORBLINK: state->cursor_blink = value->boolean; break;
    case VTERM_PROP_CURSORSHAPE: state->cursor_shape = value->number; break;
    default: break;
    }
    return 1;
}

const VTermScreenCallbacks callbacks = {
    .movecursor = cursor,
    .settermprop = term_property,
    .sb_pushline = push_line,
    .sb_popline = pop_line,
    .sb_clear = clear_history,
};

int color_component(std::string_view text) {
    if (text.empty() || text.size() > 4) return -1;
    int value = 0, scale = 0;
    for (char c : text) {
        int digit = c >= '0' && c <= '9' ? c - '0'
            : c >= 'a' && c <= 'f' ? c - 'a' + 10
            : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
        if (digit < 0) return -1;
        value = 16 * value + digit;
        scale = 16 * scale + 15;
    }
    return (255 * value + scale / 2) / scale;
}

uint32_t parse_color(std::string_view value) {
    std::string_view parts[3];
    if (value.starts_with("#")) {
        value.remove_prefix(1);
        if (value.empty() || value.size() % 3 || value.size() > 12) return 0;
        size_t width = value.size() / 3;
        for (int i = 0; i < 3; ++i) parts[i] = value.substr(i * width, width);
    } else if (value.starts_with("rgb:")) {
        value.remove_prefix(4);
        for (int i = 0; i < 2; ++i) {
            auto separator = value.find('/');
            if (separator == value.npos) return 0;
            parts[i] = value.substr(0, separator);
            value.remove_prefix(separator + 1);
        }
        parts[2] = value;
    } else return 0;
    uint32_t rgb = 0xff;
    for (auto part : parts) {
        int channel = color_component(part);
        if (channel < 0) return 0;
        rgb = rgb << 8 | static_cast<uint32_t>(channel);
    }
    return rgb;
}

int set_osc(int command, VTermStringFragment fragment, void *user) {
    auto *state = static_cast<Terminal *>(user);
    if (command >= 110 && command <= 112) {
        if (fragment.final) state->colors[command - 110] = command == 111 ? default_bg : default_fg;
        return 1;
    }
    if (command < 10 || command > 12) return 0;
    if (fragment.initial) state->osc.clear();
    if (state->osc.size() > 96 || fragment.len > 96) return 1;
    if (fragment.len) state->osc.append(fragment.str, fragment.len);
    if (!fragment.final) return 1;
    std::string_view values(state->osc);
    for (int index = command - 10; index < 3; ++index) {
        auto separator = values.find(';');
        auto value = values.substr(0, separator);
        if (value == "?") {
            const auto rgb = state->colors[index];
            char response[48];
            auto count = std::snprintf(response, sizeof(response), "\033]%d;rgb:%04x/%04x/%04x\033\\",
                index + 10, ((rgb >> 16) & 255u) * 257u, ((rgb >> 8) & 255u) * 257u, (rgb & 255u) * 257u);
            if (state->output.size() + count <= 65536) state->output.append(response, count);
        } else if (uint32_t rgb = parse_color(value)) {
            state->colors[index] = rgb;
        }
        if (separator == values.npos) break;
        values.remove_prefix(separator + 1);
    }
    return 1;
}

const VTermStateFallbacks fallbacks = { .osc = set_osc };

Terminal *handle(jlong value) {
    return reinterpret_cast<Terminal *>(static_cast<intptr_t>(value));
}

jbyteArray take_output(JNIEnv *env, Terminal *state) {
    jbyteArray result = env->NewByteArray(state->output.size());
    if (result && !state->output.empty())
        env->SetByteArrayRegion(result, 0, state->output.size(), reinterpret_cast<const jbyte *>(state->output.data()));
    state->output.clear();
    return result;
}

jint argb(const VTermScreen *screen, VTermColor color) {
    if (VTERM_COLOR_IS_DEFAULT_BG(&color)) return 0;
    if (VTERM_COLOR_IS_DEFAULT_FG(&color)) return 1;
    vterm_screen_convert_color_to_rgb(screen, &color);
    return static_cast<jint>(0xff000000u | (color.rgb.red << 16) | (color.rgb.green << 8) | color.rgb.blue);
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_local_workspace_terminal_TerminalBuffer_create(JNIEnv *, jobject) {
    auto *state = new Terminal;
    vterm_set_utf8(state->term, 1);
    vterm_screen_enable_altscreen(state->screen, 1);
    vterm_screen_enable_reflow(state->screen, true);
    vterm_screen_set_unrecognised_fallbacks(state->screen, &fallbacks, state);
    vterm_screen_set_callbacks(state->screen, &callbacks, state);
    vterm_output_set_callback(state->term, [](const char *bytes, size_t size, void *user) {
        auto &out = static_cast<Terminal *>(user)->output;
        if (out.size() + size <= 65536) out.append(bytes, size);
    }, state);
    VTermColor fg, bg;
    vterm_color_rgb(&fg, (default_fg >> 16) & 255u, (default_fg >> 8) & 255u, default_fg & 255u);
    vterm_color_rgb(&bg, (default_bg >> 16) & 255u, (default_bg >> 8) & 255u, default_bg & 255u);
    vterm_state_set_default_colors(vterm_obtain_state(state->term), &fg, &bg);
    vterm_screen_reset(state->screen, 1);
    return reinterpret_cast<intptr_t>(state);
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_terminal_TerminalBuffer_destroy(JNIEnv *, jobject, jlong value) {
    auto *state = handle(value);
    vterm_free(state->term);
    delete state;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_local_workspace_terminal_TerminalBuffer_feedBytes(JNIEnv *env, jobject, jlong value, jbyteArray data, jint size) {
    auto *state = handle(value);
    jbyte *bytes = env->GetByteArrayElements(data, nullptr);
    if (bytes) {
        vterm_input_write(state->term, reinterpret_cast<char *>(bytes), size);
        env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
    }
    vterm_screen_flush_damage(state->screen);
    return take_output(env, state);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_local_workspace_terminal_TerminalBuffer_encodeKey(JNIEnv *env, jobject, jlong value, jint key, jint cp, jint modifiers) {
    auto *state = handle(value);
    if (key) vterm_keyboard_key(state->term, static_cast<VTermKey>(key), static_cast<VTermModifier>(modifiers));
    else if (cp > 0) vterm_keyboard_unichar(state->term, cp, static_cast<VTermModifier>(modifiers));
    return take_output(env, state);
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_terminal_TerminalBuffer_resizeScreen(JNIEnv *, jobject, jlong value, jint rows, jint columns) {
    vterm_set_size(handle(value)->term, rows, columns);
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_terminal_TerminalBuffer_render(JNIEnv *env, jobject, jlong value, jint offset, jintArray destination) {
    auto *state = handle(value);
    const int history = static_cast<int>(state->history.size());
    offset = std::clamp(offset, 0, history);
    VTermPos cursor_position{};
    vterm_state_get_cursorpos(vterm_obtain_state(state->term), &cursor_position);
    int rows, columns;
    vterm_get_size(state->term, &rows, &columns);
    auto &cells = state->cells;
    cells.resize(header + rows * columns * fields);
    cells[0] = state->cursor_visible && offset == 0 ? cursor_position.row : -1;
    cells[1] = cursor_position.col;
    cells[2] = history;
    cells[3] = rows;
    cells[4] = columns;
    cells[5] = state->cursor_shape;
    cells[6] = state->cursor_blink;
    cells[7] = static_cast<jint>(state->colors[0]);
    cells[8] = static_cast<jint>(state->colors[1]);
    cells[9] = static_cast<jint>(state->colors[2]);
    for (int row = 0; row < rows; ++row) {
        const int absolute = history + row - offset;
        for (int column = 0; column < columns; ++column) {
            VTermScreenCell cell{};
            cell.fg.type = VTERM_COLOR_DEFAULT_FG;
            cell.bg.type = VTERM_COLOR_DEFAULT_BG;
            if (absolute < history) {
                const auto &line = state->history[absolute];
                if (column < static_cast<int>(line.size())) cell = line[column];
            } else {
                vterm_screen_get_cell(state->screen, {absolute - history, column}, &cell);
            }
            const int base = header + (row * columns + column) * fields;
            for (int index = 0; index < VTERM_MAX_CHARS_PER_CELL; ++index)
                cells[base + index] = static_cast<jint>(cell.chars[index]);
            cells[base + 6] = argb(state->screen, cell.attrs.reverse ? cell.bg : cell.fg);
            cells[base + 7] = argb(state->screen, cell.attrs.reverse ? cell.fg : cell.bg);
            cells[base + 8] = cell.attrs.bold | (!!cell.attrs.underline << 1) | (cell.attrs.italic << 2) |
                (cell.attrs.strike << 3) | (cell.attrs.conceal << 4);
            cells[base + 9] = cell.width;
        }
    }
    if (env->GetArrayLength(destination) >= static_cast<jsize>(cells.size()))
        env->SetIntArrayRegion(destination, 0, cells.size(), cells.data());
}
