#include <jni.h>
#include <vterm.h>

#include <algorithm>
#include <cstdint>
#include <deque>
#include <string>
#include <vector>

namespace {
constexpr int rows = 25;
constexpr int columns = 100;
constexpr int history_limit = 800;
constexpr int fields = 10;
constexpr int header = 5;

struct Terminal {
    VTerm *term = vterm_new(rows, columns);
    VTermScreen *screen = vterm_obtain_screen(term);
    std::deque<std::vector<VTermScreenCell>> history;
    std::string output;
    bool cursor_visible = true;
};

int push_line(int cols, const VTermScreenCell *cells, void *user) {
    auto &history = static_cast<Terminal *>(user)->history;
    if (history.size() == history_limit) history.pop_front();
    history.emplace_back(cells, cells + cols);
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
    if (property == VTERM_PROP_CURSORVISIBLE) static_cast<Terminal *>(user)->cursor_visible = value->boolean;
    return 1;
}

const VTermScreenCallbacks callbacks = {
    .movecursor = cursor,
    .settermprop = term_property,
    .sb_pushline = push_line,
    .sb_clear = clear_history,
};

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
    vterm_screen_set_callbacks(state->screen, &callbacks, state);
    vterm_output_set_callback(state->term, [](const char *bytes, size_t size, void *user) {
        auto &out = static_cast<Terminal *>(user)->output;
        if (out.size() + size <= 65536) out.append(bytes, size);
    }, state);
    VTermColor fg, bg;
    vterm_color_rgb(&fg, 220, 224, 236);
    vterm_color_rgb(&bg, 19, 22, 31);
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
Java_local_workspace_terminal_TerminalBuffer_render(JNIEnv *env, jobject, jlong value, jint offset, jintArray destination) {
    auto *state = handle(value);
    const int history = static_cast<int>(state->history.size());
    offset = std::clamp(offset, 0, history);
    VTermPos cursor_position{};
    vterm_state_get_cursorpos(vterm_obtain_state(state->term), &cursor_position);
    std::vector<jint> cells(header + rows * columns * fields);
    cells[0] = state->cursor_visible && offset == 0 ? cursor_position.row : -1;
    cells[1] = cursor_position.col;
    cells[2] = history;
    cells[3] = rows;
    cells[4] = columns;
    for (int row = 0; row < rows; ++row) {
        const int absolute = history + row - offset;
        for (int column = 0; column < columns; ++column) {
            VTermScreenCell cell{};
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
