#include <jni.h>
#include <android/bitmap.h>
#include <vterm.h>

#include "terminal_renderer.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <string_view>
#include <deque>
#include <iterator>
#include <optional>
#include <string>
#include <vector>
#include <unordered_map>
#include <cstring>
#include <cmath>

namespace {
using namespace walden::terminal;
constexpr int rows = 25;
constexpr int columns = 100;
constexpr uint32_t default_fg = 0xffdce0ec;
constexpr uint32_t default_bg = 0xff242a3a;
constexpr int history_limit = 800;
constexpr size_t clipboard_limit = 64 * 1024;
constexpr size_t reply_limit = 128 * 1024;
constexpr size_t apc_limit = 96 * 1024;
constexpr int kitty_flags_mask = 31;
constexpr size_t kitty_stack_limit = 32;

struct KeyboardMode {
    int flags = 0;
    std::deque<int> previous;
};

struct CanvasReadState {
    std::vector<std::weak_ptr<const std::vector<Cell>>> rows;
    std::vector<jint> damage;
    std::vector<jint> placements;
};

struct HistoryLine {
    uint64_t id;
    std::vector<VTermScreenCell> cells;
};

struct Terminal {
    VTerm *term = vterm_new(rows, columns);
    VTermScreen *screen = vterm_obtain_screen(term);
    std::deque<HistoryLine> history;
    uint64_t nextHistoryId = 0, paletteRevision = 0;
    std::string output;
    std::vector<jbyte> input;
    KeyboardMode primary_keyboard;
    KeyboardMode alternate_keyboard;
    bool alternate_screen = false;
    KeyboardMode &keyboard() { return alternate_screen ? alternate_keyboard : primary_keyboard; }

    bool cursor_visible = true;
    bool cursor_blink = true;
    int cursor_shape = VTERM_PROP_CURSORSHAPE_BLOCK;
    uint32_t palette[3] = {default_fg, default_bg, default_fg};
    uint32_t colors[3] = {default_fg, default_bg, default_fg};
    bool dynamic_colors[3] = {};
    std::string osc;
    int line_serial = 0;
    int progress = 0;
    std::string apc;
    bool apcOverflow = false;
    Graphics graphics;
    int cellWidth = 10, cellHeight = 20;
    std::string clipboard;
    std::string clipboardTransfer;
    VTermSelectionMask pendingClipboard = static_cast<VTermSelectionMask>(0);
    bool clipboardWrite = false;
    bool clipboardOverflow = false;
    std::array<char, 4096> selectionBuffer{};
    std::vector<std::string> links;
    std::unordered_map<std::string, uint32_t> linkIds;
    std::shared_ptr<const Frame> published;
    int publishedOffset = -1;
    int publishedRevision = -1;
    int revision = 0;
    std::vector<std::shared_ptr<const std::vector<Cell>>> liveRows;
    std::vector<bool> dirtyRows;
    std::unique_ptr<CanvasReadState> canvas;
    uint32_t activeLinks[2] = {};
};

int push_line(int cols, const VTermScreenCell *cells, void *user) {
    auto &terminal = *static_cast<Terminal *>(user);
    auto &history = terminal.history;
    ++terminal.line_serial;
    if (history.size() == history_limit) history.pop_front();
    terminal.graphics.prune(terminal.line_serial - static_cast<int>(history.size()));
    history.emplace_back(HistoryLine{++terminal.nextHistoryId, {cells, cells + cols}});
    return 1;
}

int pop_line(int cols, VTermScreenCell *cells, void *user) {
    auto &terminal = *static_cast<Terminal *>(user);
    auto &history = terminal.history;
    if (history.empty()) return 0;
    --terminal.line_serial;
    auto &line = history.back().cells;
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
    auto &terminal = *static_cast<Terminal *>(user);
    terminal.history.clear();
    terminal.graphics.prune(terminal.line_serial);
    return 1;
}

int cursor(VTermPos, VTermPos, int visible, void *user) {
    static_cast<Terminal *>(user)->cursor_visible = visible;
    return 1;
}

int term_property(VTermProp property, VTermValue *value, void *user) {
    auto *state = static_cast<Terminal *>(user);
    switch (property) {
    case VTERM_PROP_ALTSCREEN:
        if (state->alternate_screen != static_cast<bool>(value->boolean)) {
            const int leaving = state->alternate_screen ? 1 : 0;
            VTermValue link{};
            vterm_state_get_penattr(vterm_obtain_state(state->term), VTERM_ATTR_HYPERLINK, &link);
            state->activeLinks[leaving] = link.number;
            if (leaving) state->graphics.clearScreen(true);
            state->alternate_screen = value->boolean;
            vterm_state_set_hyperlink(vterm_obtain_state(state->term), state->activeLinks[state->alternate_screen]);
            std::fill(state->dirtyRows.begin(), state->dirtyRows.end(), true);
        }
        break;
    case VTERM_PROP_CURSORVISIBLE: state->cursor_visible = value->boolean; break;
    case VTERM_PROP_CURSORBLINK: state->cursor_blink = value->boolean; break;
    case VTERM_PROP_CURSORSHAPE: state->cursor_shape = value->number; break;
    default: break;
    }
    return 1;
}

int damage(VTermRect rect, void *user) {
    auto &state = *static_cast<Terminal *>(user);
    const int end = std::min(rect.end_row, static_cast<int>(state.dirtyRows.size()));
    for (int row = std::max(0, rect.start_row); row < end; ++row) state.dirtyRows[row] = true;
    return 1;
}

constexpr auto callbacks = [] {
    VTermScreenCallbacks handlers{};
    handlers.damage = damage;
    handlers.movecursor = cursor;
    handlers.settermprop = term_property;
    handlers.sb_pushline = push_line;
    handlers.sb_popline = pop_line;
    handlers.sb_clear = clear_history;
    return handlers;
}();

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
        if (fragment.final) {
            const int index = command - 110;
            state->dynamic_colors[index] = false;
            state->colors[index] = state->palette[index];
        }
        return 1;
    }
    if (command != 8 && command != 9 && (command < 10 || command > 12)) return 0;
    const size_t limit = command == 8 ? 8192 : 96;
    if (fragment.initial) state->osc.clear();
    if (fragment.len > limit || state->osc.size() + fragment.len > limit) {
        state->osc.assign(limit + 1, '\0');
        return 1;
    }
    if (fragment.len) state->osc.append(fragment.str, fragment.len);
    if (!fragment.final) return 1;
    std::string_view values(state->osc);
    if (command == 8) {
        const auto delimiter = values.find(';');
        if (delimiter == values.npos) return 1;
        auto uri = values.substr(delimiter + 1);
        uint32_t id = 0;
        if (!uri.empty() && !std::any_of(uri.begin(), uri.end(), [](unsigned char c) { return c < 32 || c == 127; })) {
            std::string value(uri);
            if (const auto known = state->linkIds.find(value); known != state->linkIds.end()) id = known->second;
            else if (state->links.size() < 1024) {
                state->links.push_back(value);
                id = static_cast<uint32_t>(state->links.size());
                state->linkIds.emplace(std::move(value), id);
            }
        }
        vterm_state_set_hyperlink(vterm_obtain_state(state->term), id);
        return 1;
    }
    if (command == 9) {
        if (!values.starts_with("4;")) return 0;
        values.remove_prefix(2);
        if (values.empty() || values[0] < '0' || values[0] > '4') return 1;
        int status = values[0] - '0', percent = 0;
        values.remove_prefix(1);
        if (!values.empty()) {
            if (values[0] != ';' || values.size() > 4) return 1;
            values.remove_prefix(1);
            for (char value : values) {
                if (value < '0' || value > '9') return 1;
                percent = percent * 10 + value - '0';
            }
        }
        state->progress = status == 0 ? 0 : (status << 8) | std::min(100, percent);
        return 1;
    }
    for (int index = command - 10; index < 3; ++index) {
        auto separator = values.find(';');
        auto value = values.substr(0, separator);
        if (value == "?") {
            const auto rgb = state->colors[index];
            char response[48];
            auto count = std::snprintf(response, sizeof(response), "\033]%d;rgb:%04x/%04x/%04x\033\\",
                index + 10, ((rgb >> 16) & 255u) * 257u, ((rgb >> 8) & 255u) * 257u, (rgb & 255u) * 257u);
            if (state->output.size() + count <= reply_limit) state->output.append(response, count);
        } else if (uint32_t rgb = parse_color(value)) {
            state->dynamic_colors[index] = true;
            state->colors[index] = rgb;
        }
        if (separator == values.npos) break;
        values.remove_prefix(separator + 1);
    }
    return 1;
}

int keyboard_csi(const char *leader, const long args[], int count, const char *intermediate, char command, void *user) {
    auto &state = *static_cast<Terminal *>(user);
    if (command == 't' && (!leader || !*leader) && (!intermediate || !*intermediate) && count == 1) {
        int rows, cols;
        vterm_get_size(state.term, &rows, &cols);
        int response, height, width;
        switch (CSI_ARG_OR(args[0], 0)) {
        case 14: response = 4; height = rows * state.cellHeight; width = cols * state.cellWidth; break;
        case 16: response = 6; height = state.cellHeight; width = state.cellWidth; break;
        case 18: response = 8; height = rows; width = cols; break;
        default: return 0;
        }
        char report[32];
        const auto length = std::snprintf(report, sizeof(report), "\033[%d;%d;%dt", response, height, width);
        if (state.output.size() + length <= reply_limit) state.output.append(report, length);
        return 1;
    }
    if (command != 'u' || !leader || !leader[0] || leader[1] || (intermediate && *intermediate)) return 0;
    auto &keyboard = state.keyboard();
    const long value = count ? CSI_ARG_OR(args[0], 0) : 0;
    const int flags = value & kitty_flags_mask;
    switch (*leader) {
    case '?': {
        if (value || count > 1) return 0;
        char response[16];
        const int length = std::snprintf(response, sizeof(response), "\033[?%du", keyboard.flags);
        if (state.output.size() + length <= reply_limit) state.output.append(response, length);
        return 1;
    }
    case '=':
        switch (count > 1 ? CSI_ARG_OR(args[1], 1) : 1) {
        case 1: keyboard.flags = flags; break;
        case 2: keyboard.flags |= flags; break;
        case 3: keyboard.flags &= ~flags; break;
        default: break;
        }
        return 1;
    case '>':
        if (keyboard.previous.size() == kitty_stack_limit) keyboard.previous.pop_front();
        keyboard.previous.push_back(keyboard.flags);
        keyboard.flags = flags;
        return 1;
    case '<': {
        const size_t pops = std::max(1L, value);
        if (pops >= keyboard.previous.size()) {
            keyboard.previous.clear();
            keyboard.flags = 0;
        } else {
            const size_t size = keyboard.previous.size() - pops;
            keyboard.flags = keyboard.previous[size];
            keyboard.previous.resize(size);
        }
        return 1;
    }
    default: return 0;
    }
}

int graphics_apc(VTermStringFragment fragment, void *user) {
    auto &state = *static_cast<Terminal *>(user);
    if (fragment.initial) {
        state.apc.clear();
        state.apcOverflow = false;
    }
    if (fragment.len > apc_limit - state.apc.size()) state.apcOverflow = true;
    if (!state.apcOverflow && fragment.len) state.apc.append(fragment.str, fragment.len);
    if (fragment.final && !state.apcOverflow) {
        auto *vtstate = vterm_obtain_state(state.term);
        VTermPos position{};
        vterm_state_get_cursorpos(vtstate, &position);
        const int absolute = position.row + (state.alternate_screen ? 0 : state.line_serial);
        const auto advance = state.graphics.process(state.apc, absolute, position.col, state.alternate_screen,
            state.cellWidth, state.cellHeight, state.output);
        if (advance.rows > 0)
            vterm_state_advance_image(vtstate, std::min(advance.rows, 128), std::min(advance.columns, 512));
    }
    return 1;
}

int set_selection(VTermSelectionMask mask, VTermStringFragment fragment, void *user) {
    auto &state = *static_cast<Terminal *>(user);
    if (!(mask & VTERM_SELECTION_CLIPBOARD)) return 1;
    if (fragment.initial) {
        state.clipboardTransfer.clear();
        state.clipboardOverflow = false;
    }
    if (fragment.len > clipboard_limit - state.clipboardTransfer.size()) state.clipboardOverflow = true;
    if (!state.clipboardOverflow && fragment.len) state.clipboardTransfer.append(fragment.str, fragment.len);
    if (fragment.final && !state.clipboardOverflow) {
        state.clipboard = std::move(state.clipboardTransfer);
        state.clipboardWrite = true;
    }
    return 1;
}

int query_selection(VTermSelectionMask mask, void *user) {
    auto &state = *static_cast<Terminal *>(user);
    if (mask & VTERM_SELECTION_CLIPBOARD) state.pendingClipboard = mask;
    return 1;
}

constexpr VTermSelectionCallbacks selections{set_selection, query_selection};

constexpr auto fallbacks = [] {
    VTermStateFallbacks handlers{};
    handlers.csi = keyboard_csi;
    handlers.osc = set_osc;
    handlers.apc = graphics_apc;
    return handlers;
}();

Terminal *handle(jlong value) {
    return reinterpret_cast<Terminal *>(static_cast<intptr_t>(value));
}

jbyteArray take_output(JNIEnv *env, Terminal *state) {
    if (state->output.empty()) return nullptr;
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
Java_com_w57736e_walden_terminal_TerminalBuffer_create(JNIEnv *, jobject) {
    auto *state = new Terminal;
    vterm_set_utf8(state->term, 1);
    vterm_screen_enable_altscreen(state->screen, 1);
    vterm_screen_enable_reflow(state->screen, true);
    vterm_screen_set_unrecognised_fallbacks(state->screen, &fallbacks, state);
    vterm_screen_set_callbacks(state->screen, &callbacks, state);
    vterm_screen_set_damage_merge(state->screen, VTERM_DAMAGE_ROW);
    vterm_state_set_selection_callbacks(vterm_obtain_state(state->term), &selections, state,
        state->selectionBuffer.data(), state->selectionBuffer.size());
    state->dirtyRows.assign(rows, true);
    vterm_output_set_callback(state->term, [](const char *bytes, size_t size, void *user) {
        auto &out = static_cast<Terminal *>(user)->output;
        if (out.size() + size <= reply_limit) out.append(bytes, size);
    }, state);
    VTermColor fg, bg;
    vterm_color_rgb(&fg, (default_fg >> 16) & 255u, (default_fg >> 8) & 255u, default_fg & 255u);
    vterm_color_rgb(&bg, (default_bg >> 16) & 255u, (default_bg >> 8) & 255u, default_bg & 255u);
    vterm_state_set_default_colors(vterm_obtain_state(state->term), &fg, &bg);
    vterm_screen_reset(state->screen, 1);
    return reinterpret_cast<intptr_t>(state);
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_destroy(JNIEnv *, jobject, jlong value) {
    auto *state = handle(value);
    vterm_free(state->term);
    delete state;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_feedBytes(JNIEnv *env, jobject, jlong value, jbyteArray data, jint offset, jint size) {
    auto *state = handle(value);
    if (size <= 0 || offset < 0 || offset > env->GetArrayLength(data) - size) return nullptr;
    state->input.resize(size);
    env->GetByteArrayRegion(data, offset, size, state->input.data());
    vterm_input_write(state->term, reinterpret_cast<const char *>(state->input.data()), size);
    vterm_screen_flush_damage(state->screen);
    ++state->revision;
    return take_output(env, state);
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_applyPalette(JNIEnv *env, jobject, jlong value, jintArray colors) {
    jint entries[19];
    if (env->GetArrayLength(colors) != std::size(entries)) return;
    env->GetIntArrayRegion(colors, 0, std::size(entries), entries);
    auto &terminal = *handle(value);
    for (int index = 0; index < 3; ++index) {
        terminal.palette[index] = entries[index];
        if (!terminal.dynamic_colors[index]) terminal.colors[index] = entries[index];
    }
    ++terminal.revision;
    ++terminal.paletteRevision;
    std::fill(terminal.dirtyRows.begin(), terminal.dirtyRows.end(), true);
    auto *state = vterm_obtain_state(terminal.term);
    auto rgb = [](uint32_t color) {
        VTermColor result;
        vterm_color_rgb(&result, color >> 16 & 255, color >> 8 & 255, color & 255);
        return result;
    };
    auto fg = rgb(entries[0]);
    auto bg = rgb(entries[1]);
    vterm_state_set_default_colors(state, &fg, &bg);
    for (int index = 0; index < 16; ++index) {
        auto ansi = rgb(entries[index + 3]);
        vterm_state_set_palette_color(state, index, &ansi);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_feedState(JNIEnv *, jobject, jlong value) {
    const auto &state = *handle(value);
    return state.progress | ((state.clipboardWrite || state.pendingClipboard) ? 0x1000 : 0);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_resolveViewportBackground(JNIEnv *, jobject, jlong value, jboolean infer) {
    const auto &terminal = *handle(value);
    if (terminal.dynamic_colors[1]) return static_cast<jint>(terminal.colors[1]);
    if (!infer || !terminal.alternate_screen) return 0;

    int height, width;
    vterm_get_size(terminal.term, &height, &width);
    constexpr int grid = 5;
    std::array<jint, grid * grid> samples{};
    // Sample the application body above its usual bottom status line.
    for (int row = 0; row < grid; ++row) {
        for (int col = 0; col < grid; ++col) {
            VTermScreenCell cell{};
            const VTermPos position{(height - 1) * row / grid, (width - 1) * (col + 1) / (grid + 1)};
            if (!vterm_screen_get_cell(terminal.screen, position, &cell)) continue;
            const jint bg = argb(terminal.screen, cell.attrs.reverse ? cell.fg : cell.bg);
            samples[row * grid + col] = bg == 1 ? static_cast<jint>(terminal.colors[0]) : bg;
        }
    }
    jint background = 0;
    auto support = std::count(samples.begin(), samples.end(), background);
    for (const auto color : samples) {
        if (color == background) continue;
        const auto count = std::count(samples.begin(), samples.end(), color);
        if (count > support) {
            background = color;
            support = count;
        }
    }
    return background;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_keyboardFlags(JNIEnv *, jobject, jlong value) {
    return handle(value)->keyboard().flags;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_encodeKey(JNIEnv *env, jobject, jlong value, jint key, jint cp, jint modifiers) {
    auto *state = handle(value);
    if (key) vterm_keyboard_key(state->term, static_cast<VTermKey>(key), static_cast<VTermModifier>(modifiers));
    else if (cp > 0) vterm_keyboard_unichar(state->term, cp, static_cast<VTermModifier>(modifiers));
    return take_output(env, state);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_encodeClick(JNIEnv *env, jobject, jlong value, jint row, jint column, jint modifiers) {
    auto *state = handle(value);
    const auto mod = static_cast<VTermModifier>(modifiers);
    vterm_mouse_move(state->term, row, column, mod);
    vterm_mouse_button(state->term, 1, true, mod);
    vterm_mouse_button(state->term, 1, false, mod);
    return take_output(env, state);
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_resizeScreen(JNIEnv *, jobject, jlong value, jint rows, jint columns) {
    auto &state = *handle(value);
    vterm_set_size(state.term, rows, columns);
    state.dirtyRows.assign(rows, true);
    state.liveRows.clear();
    if (state.canvas) state.canvas->rows.clear();
    ++state.revision;
}

namespace {
Cell convertCell(const Terminal &state, const VTermScreenCell &cell) {
    Cell result{};
    for (int index = 0; index < VTERM_MAX_CHARS_PER_CELL; ++index) result[index] = cell.chars[index];
    result[6] = argb(state.screen, cell.attrs.reverse ? cell.bg : cell.fg);
    result[7] = argb(state.screen, cell.attrs.reverse ? cell.fg : cell.bg);
    result[8] = cell.attrs.bold | (cell.attrs.italic << 2) | (cell.attrs.strike << 3) |
        (cell.attrs.conceal << 4) | (cell.attrs.underline << 5);
    result[9] = cell.width;
    result[10] = argb(state.screen, cell.underline_color);
    result[11] = cell.hyperlink;
    return result;
}

std::shared_ptr<const Frame> snapshot(Terminal &state, int offset) {
    const int history = state.alternate_screen ? 0 : static_cast<int>(state.history.size());
    offset = std::clamp(offset, 0, history);
    if (offset == state.publishedOffset && state.revision == state.publishedRevision) return state.published;

    VTermPos cursor{};
    vterm_state_get_cursorpos(vterm_obtain_state(state.term), &cursor);
    int rows, columns;
    vterm_get_size(state.term, &rows, &columns);
    auto frame = std::make_shared<Frame>();
    frame->header = {state.cursor_visible && offset == 0 ? cursor.row : -1, cursor.col, history, rows, columns,
        state.cursor_shape, state.cursor_blink, static_cast<int>(state.colors[0]), static_cast<int>(state.colors[1]),
        static_cast<int>(state.colors[2]), state.alternate_screen, state.line_serial};
    frame->rows.resize(rows);
    state.liveRows.resize(rows);
    const auto& previous = state.published;
    const int position = state.line_serial - offset;
    const bool reuseHistory = previous && previous->header[4] == columns &&
        previous->paletteRevision == state.paletteRevision;
    const int previousPosition = reuseHistory ? previous->header[11] - state.publishedOffset : 0;
    if (offset > 0) frame->historyIds.resize(rows);
    frame->paletteRevision = state.paletteRevision;
    for (int row = 0; row < rows; ++row) {
        const int absolute = history + row - offset;

        if (absolute >= history) {
            const int live = absolute - history;
            if (!state.liveRows[live] || state.dirtyRows[live]) {
                auto updated = std::make_shared<std::vector<Cell>>(columns);
                for (int column = 0; column < columns; ++column) {
                    VTermScreenCell cell{};
                    vterm_screen_get_cell(state.screen, {live, column}, &cell);
                    (*updated)[column] = convertCell(state, cell);
                }
                state.liveRows[live] = std::move(updated);
                state.dirtyRows[live] = false;
            }
            frame->rows[row] = state.liveRows[live];
        } else {
            const auto &historyLine = state.history[absolute];
            frame->historyIds[row] = historyLine.id;
            const int previousRow = position + row - previousPosition;
            if (reuseHistory && previousRow >= 0 && previousRow < static_cast<int>(previous->historyIds.size()) &&
                previous->historyIds[previousRow] == historyLine.id) {
                frame->rows[row] = previous->rows[previousRow];
                continue;
            }
            const auto& line = historyLine.cells;
            VTermScreenCell empty{};
            empty.fg.type = VTERM_COLOR_DEFAULT_FG;
            empty.bg.type = VTERM_COLOR_DEFAULT_BG;
            empty.underline_color.type = VTERM_COLOR_DEFAULT_FG;
            empty.width = 1;
            auto historical = std::make_shared<std::vector<Cell>>(columns);
            for (int column = 0; column < columns; ++column)
                (*historical)[column] = convertCell(state, column < static_cast<int>(line.size()) ? line[column] : empty);
            frame->rows[row] = std::move(historical);
        }
    }
    const int firstRow = state.alternate_screen ? 0 : state.line_serial - offset;
    for (const auto &placement : state.graphics.placements()) {
        if (placement.alternate != state.alternate_screen || placement.row >= firstRow + rows ||
                placement.row < firstRow - 128) continue;
        auto item = placement;
        item.row -= firstRow;
        frame->images.push_back(std::move(item));
    }
    std::stable_sort(frame->images.begin(), frame->images.end(), [](const auto &a, const auto &b) { return a.z < b.z; });
    frame->header[12] = static_cast<int>(frame->images.size());
    state.published = frame;
    state.publishedOffset = offset;
    state.publishedRevision = state.revision;
    return frame;
}

jbyteArray bytes(JNIEnv *env, std::string_view content) {
    auto result = env->NewByteArray(content.size());
    if (result && !content.empty())
        env->SetByteArrayRegion(result, 0, content.size(), reinterpret_cast<const jbyte *>(content.data()));
    return result;
}

struct SelectionGrid {
    Terminal &state;
    int rows = 0, columns = 0;
    const int origin = state.alternate_screen ? 0 : state.line_serial;
    const int history = state.alternate_screen ? 0 : static_cast<int>(state.history.size());

    explicit SelectionGrid(Terminal &terminal) : state(terminal) {
        vterm_get_size(state.term, &rows, &columns);
    }

    bool contains(int row) const { return row >= origin - history && row < origin + rows; }

    VTermScreenCell cell(int row, int column) const {
        VTermScreenCell result{};
        if (row >= origin) vterm_screen_get_cell(state.screen, {row - origin, column}, &result);
        else {
            const auto &line = state.history[history + row - origin].cells;
            if (static_cast<size_t>(column) < line.size()) result = line[column];
        }
        return result;
    }

    int end(int row, int column) const {
        return std::min(columns, column + std::max(1, static_cast<int>(cell(row, column).width)));
    }
};

bool wordCharacter(uint32_t codepoint) {
    if (codepoint == 0 || codepoint == UINT32_MAX) return false;
    if (codepoint < 128)
        return (codepoint >= 'a' && codepoint <= 'z') || (codepoint >= 'A' && codepoint <= 'Z') ||
            (codepoint >= '0' && codepoint <= '9') || codepoint == '_';
    return (codepoint < 0x2000 || (codepoint >= 0x2c00 && codepoint < 0x3000)) && codepoint != 0xa0;
}

std::pair<int, int> selectionBounds(const SelectionGrid &grid, int row, int column, bool word) {
    while (column > 0 && grid.cell(row, column).chars[0] == UINT32_MAX) --column;
    int first = column, last = grid.end(row, column);
    if (word && wordCharacter(grid.cell(row, column).chars[0])) {
        while (first > 0) {
            int previous = first - 1;
            while (previous > 0 && grid.cell(row, previous).chars[0] == UINT32_MAX) --previous;
            if (!wordCharacter(grid.cell(row, previous).chars[0])) break;
            first = previous;
        }
        while (last < grid.columns && wordCharacter(grid.cell(row, last).chars[0])) last = grid.end(row, last);
    }
    return {first, last};
}

void appendUtf8(std::string &text, uint32_t cp) {
    if (cp <= 0x7f) text.push_back(static_cast<char>(cp));
    else if (cp <= 0x7ff) {
        text.push_back(static_cast<char>(0xc0 | (cp >> 6)));
        text.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    } else if (cp <= 0xffff) {
        text.push_back(static_cast<char>(0xe0 | (cp >> 12)));
        text.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
        text.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    } else if (cp <= 0x10ffff) {
        text.push_back(static_cast<char>(0xf0 | (cp >> 18)));
        text.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3f)));
        text.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
        text.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    }
}

std::optional<std::string> selectionText(const SelectionGrid &grid, int firstRow, int firstColumn,
    int lastRow, int lastColumn) {
    if (!grid.contains(firstRow) || !grid.contains(lastRow) || firstRow > lastRow ||
        firstColumn < 0 || firstColumn >= grid.columns || lastColumn < 1 || lastColumn > grid.columns ||
        (firstRow == lastRow && firstColumn >= lastColumn)) return std::nullopt;
    std::string text;
    for (int row = firstRow; row <= lastRow; ++row) {
        const auto lineStart = text.size();
        const int first = row == firstRow ? firstColumn : 0;
        const int last = row == lastRow ? lastColumn : grid.columns;
        for (int col = first; col < last; ++col) {
            const auto cell = grid.cell(row, col);
            if (cell.chars[0] == UINT32_MAX) continue;
            if (!cell.chars[0] || cell.attrs.conceal) text.push_back(' ');
            else for (uint32_t cp : cell.chars) {
                if (!cp) break;
                appendUtf8(text, cp);
            }
            if (text.size() > 240 * 1024) return std::nullopt;
        }
        if (row < lastRow) {
            while (text.size() > lineStart && text.back() == ' ') text.pop_back();
            text.push_back('\n');
        }
    }
    return text;
}
}

extern "C" JNIEXPORT jint JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_selectionSpan(JNIEnv *, jobject, jlong value, jint row, jint column,
    jboolean alternate, jboolean word) {
    SelectionGrid grid(*handle(value));
    if (grid.state.alternate_screen != alternate || !grid.contains(row) || column < 0 || column >= grid.columns) return -1;
    const auto [first, last] = selectionBounds(grid, row, column, word);
    return (first << 16) | last;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_copySelection(JNIEnv *env, jobject, jlong value, jint firstRow,
    jint firstColumn, jint lastRow, jint lastColumn, jboolean alternate) {
    SelectionGrid grid(*handle(value));
    if (grid.state.alternate_screen != alternate) return nullptr;
    const auto text = selectionText(grid, firstRow, firstColumn, lastRow, lastColumn);
    return text ? bytes(env, *text) : nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_pasteBoundary(JNIEnv *env, jobject, jlong value, jboolean begin) {
    auto *state = handle(value);
    if (begin) vterm_keyboard_start_paste(state->term);
    else vterm_keyboard_end_paste(state->term);
    return take_output(env, state);
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_render(JNIEnv *env, jobject, jlong value, jint offset, jintArray destination) {
    auto &state = *handle(value);
    auto frame = snapshot(state, offset);
    const auto size = env->GetArrayLength(destination);
    if (size < frameHeader) return;
    env->SetIntArrayRegion(destination, 0, frameHeader, frame->header.data());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_renderCanvas(JNIEnv *env, jobject, jlong value, jint offset,
    jintArray header, jintArray destination, jintArray damage, jboolean reset) {
    auto &state = *handle(value);
    auto frame = snapshot(state, offset);
    const int rows = frame->header[3], columns = frame->header[4];
    if (env->GetArrayLength(header) != frameHeader || env->GetArrayLength(destination) != rows * columns * cellFields ||
        env->GetArrayLength(damage) != rows) return false;
    if (!state.canvas) state.canvas = std::make_unique<CanvasReadState>();
    auto &cache = *state.canvas;
    if (reset) cache.rows.clear();
    cache.rows.resize(rows);
    cache.damage.resize(rows);
    for (int row = 0; row < rows; ++row) {
        const auto &source = frame->rows[row];
        const bool changed = cache.rows[row].lock() != source;
        cache.damage[row] = changed;
        if (changed) {
            env->SetIntArrayRegion(destination, row * columns * cellFields, columns * cellFields, source->front().data());
            cache.rows[row] = source;
        }
    }
    env->SetIntArrayRegion(header, 0, frameHeader, frame->header.data());
    env->SetIntArrayRegion(damage, 0, rows, cache.damage.data());
    return true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_releaseCanvas(JNIEnv *, jobject, jlong value) {
    handle(value)->canvas.reset();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_canvasPlacements(JNIEnv *env, jobject, jlong value, jint offset,
    jfloat cellWidth, jfloat cellHeight, jintArray destination) {
    auto &state = *handle(value);
    auto frame = snapshot(state, offset);
    constexpr int placementFields = 12;
    const int capacity = env->GetArrayLength(destination) / placementFields;
    const int count = std::min(static_cast<int>(frame->images.size()), capacity);
    if (count == 0 || !state.canvas) return 0;
    auto &data = state.canvas->placements;
    data.clear();
    data.reserve(count * placementFields);
    for (int index = 0; index < count; ++index) {
        const auto &item = frame->images[index];
        const auto rect = imageRect(item, cellWidth, cellHeight);
        data.insert(data.end(), {static_cast<int>(item.image->version), item.image->width, item.image->height,
            imageLayer(item), item.x, item.y, item.width, item.height,
            static_cast<int>(std::lround(rect.x)), static_cast<int>(std::lround(rect.y)),
            static_cast<int>(std::lround(rect.width)), static_cast<int>(std::lround(rect.height))});
    }
    env->SetIntArrayRegion(destination, 0, data.size(), data.data());
    return count;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_copyCanvasBitmap(JNIEnv *env, jobject, jlong value, jint offset,
    jint version, jobject bitmap) {
    auto frame = snapshot(*handle(value), offset);
    const auto match = std::find_if(frame->images.begin(), frame->images.end(), [version](const auto &item) {
        return item.image->version == static_cast<uint32_t>(version);
    });
    if (match == frame->images.end()) return false;
    const auto &image = *match->image;
    AndroidBitmapInfo info{};
    void *pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width != static_cast<uint32_t>(image.width) ||
        info.height != static_cast<uint32_t>(image.height) || info.stride < info.width * 4 ||
        AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    const size_t rowBytes = info.width * 4;
    for (int row = 0; row < image.height; ++row) {
        const auto *source = image.pixels.data() + row * rowBytes;
        auto *target = static_cast<uint8_t *>(pixels) + row * info.stride;
        if (image.premultiplied) std::memcpy(target, source, rowBytes);
        else {
            for (size_t x = 0; x < rowBytes; x += 4) {
                const int alpha = source[x + 3];
                for (int channel = 0; channel < 3; ++channel)
                    target[x + channel] = (source[x + channel] * alpha + 127) / 255;
                target[x + 3] = alpha;
            }
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_publishFrame(JNIEnv *env, jobject, jlong value, jlong renderer, jint offset,
    jintArray header, jfloatArray geometry, jint width, jint height, jint focus, jint generation, jboolean cursor, jboolean ring,
    jint selectionStart, jint selectionEnd, jint selectionColor, jint selectionLine, jint selectionAlternate) {
    auto frame = snapshot(*handle(value), offset);
    float coords[9];
    if (env->GetArrayLength(geometry) != std::size(coords)) return;
    env->GetFloatArrayRegion(geometry, 0, std::size(coords), coords);
    env->SetIntArrayRegion(header, 0, frameHeader, frame->header.data());
    const int cellCount = frame->header[3] * frame->header[4];
    const bool selected = selectionStart < selectionEnd && selectionStart >= 0 && selectionEnd <= cellCount &&
        frame->header[11] == selectionLine && frame->header[10] == selectionAlternate;
    submit(env, renderer, std::move(frame), {coords[0], coords[1], coords[2], coords[3],
        coords[4], coords[5], coords[6], coords[7], coords[8], static_cast<uint32_t>(focus), width, height, generation,
        static_cast<bool>(cursor), static_cast<bool>(ring), selected ? selectionStart : 0, selected ? selectionEnd : 0,
        selected ? static_cast<uint32_t>(selectionColor) : 0U});
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_setCellGeometry(JNIEnv *, jobject, jlong value, jint width, jint height) {
    auto &state = *handle(value);
    state.cellWidth = std::max(1, width);
    state.cellHeight = std::max(1, height);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_takeClipboardWrite(JNIEnv *env, jobject, jlong value) {
    auto &state = *handle(value);
    if (!state.clipboardWrite) return nullptr;
    state.clipboardWrite = false;
    auto result = bytes(env, state.clipboard);
    state.clipboard.clear();
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_takeClipboardQuery(JNIEnv *, jobject, jlong value) {
    auto &state = *handle(value);
    const int mask = state.pendingClipboard;
    state.pendingClipboard = static_cast<VTermSelectionMask>(0);
    return mask;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_clipboardResponse(JNIEnv *env, jobject, jlong value, jint mask, jbyteArray input) {
    auto &state = *handle(value);
    const size_t length = env->GetArrayLength(input);
    if (length > clipboard_limit) return nullptr;
    std::string data(length, '\0');
    if (length) env->GetByteArrayRegion(input, 0, length, reinterpret_cast<jbyte *>(data.data()));
    vterm_state_send_selection(vterm_obtain_state(state.term), static_cast<VTermSelectionMask>(mask),
        {data.data(), data.size(), true, true});
    return take_output(env, &state);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_w57736e_walden_terminal_TerminalBuffer_hyperlink(JNIEnv *env, jobject, jlong value, jint offset, jint row, jint column) {
    const auto &state = *handle(value);
    auto frame = snapshot(*handle(value), offset);
    const int rows = frame->header[3], columns = frame->header[4];
    if (row < 0 || row >= rows || column < 0 || column >= columns) return nullptr;
    if (column && (*frame->rows[row])[column][0] == -1) --column;
    const unsigned id = (*frame->rows[row])[column][11];
    return id && id <= state.links.size() ? bytes(env, state.links[id - 1]) : nullptr;
}
