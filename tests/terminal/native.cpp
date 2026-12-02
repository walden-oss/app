#include "../../app/src/main/cpp/terminal_screen.cpp"

#include <cassert>
#include <chrono>
#include <iostream>

// Exercise the real libvterm callbacks and immutable screen frames without an Android View.
void walden::terminal::submit(JNIEnv *, jlong, std::shared_ptr<const Frame>, const Viewport &) {}

static void feed(Terminal &term, std::string_view data) {
    vterm_input_write(term.term, data.data(), data.size());
    vterm_screen_flush_damage(term.screen);
    ++term.revision;
}

static void runChecks(Terminal &term) {
    feed(term, "\033[4:3;58:2::255:32:0m\033]8;id=sample;https://example.org\033\\A\033]8;;\033\\");
    feed(term, "\033[4:2;58:5:46mB\033[4:4mC\033[4:5mD\033[59;4:0mE");
    auto frame = snapshot(term, 0);
    const auto &line = *frame->rows[0];
    assert((line[0][8] >> 5) == VTERM_UNDERLINE_CURLY && static_cast<uint32_t>(line[0][10]) == 0xffff2000);
    assert(line[0][11] == 1 && term.links[0] == "https://example.org");
    assert((line[1][8] >> 5) == VTERM_UNDERLINE_DOUBLE && static_cast<uint32_t>(line[1][10]) == 0xff00ff00);
    assert(line[1][11] == 0 && (line[2][8] >> 5) == VTERM_UNDERLINE_DOTTED);
    assert((line[3][8] >> 5) == VTERM_UNDERLINE_DASHED && (line[4][8] >> 5) == VTERM_UNDERLINE_OFF);
    assert(line[4][10] == 1);
    auto unchanged = frame->rows[1];
    feed(term, "F");
    assert(snapshot(term, 0)->rows[1] == unchanged);

    feed(term, "\033[>3u\033[?u");
    assert(term.output == "\033[?3u");
    term.output.clear();
    feed(term, "\033[?1049h\033[?u\033[>31u\033[?u\033[?1049l\033[?u\033[<u\033[?u");
    assert(term.output == "\033[?0u\033[?31u\033[?3u\033[?0u");
    term.output.clear();

    feed(term, "\033]52;c;aGVs");
    feed(term, "bG8=\007\033]52;c;?\007");
    assert(term.clipboardWrite && term.clipboard == "hello");
    assert(term.pendingClipboard & VTERM_SELECTION_CLIPBOARD);
    const std::string utf8 = "中文";
    vterm_state_send_selection(vterm_obtain_state(term.term), VTERM_SELECTION_CLIPBOARD,
        {utf8.data(), utf8.size(), true, true});
    assert(term.output == "\033]52;c;5Lit5paH\033\\");
    term.output.clear();

    feed(term, "\033_Gi=7,a=q,s=1,v=1,f=24;AAAA\033\\");
    assert(term.output == "\033_Gi=7;OK\033\\" && snapshot(term, 0)->images.empty());
    term.output.clear();

    // Split the APC at a PTY read boundary and at the transmission chunk boundary.
    feed(term, "\033_Gi=8,a=T,s=1,v=1,f=32,C=1,m=1;/w");
    feed(term, "AA\033\\\033_Gm=0;/w==\033\\");
    frame = snapshot(term, 0);
    assert(frame->images.size() == 1 && frame->images[0].image->pixels == (std::vector<uint8_t>{255, 0, 0, 255}));
    assert(term.output == "\033_Gi=8;OK\033\\");
    term.output.clear();

    feed(term, "\033_Ga=d,d=I,i=8;\033\\\033_Ga=q,e=T,i=9,C=1,U=1;\033\\");
    assert(snapshot(term, 0)->images.empty() && term.output == "\033_Gi=9,e=T,C=1;OK\033\\");
    term.output.clear();


    feed(term, "\033_Ga=T,i=23,q=2,f=100,C=1;iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGMQVDL+DwACFAFmBODefwAAAABJRU5ErkJggg==\033\\");
    frame = snapshot(term, 0);
    assert(frame->images.size() == 1 && frame->images[0].image->premultiplied);
    assert(frame->images[0].image->pixels == (std::vector<uint8_t>{17, 34, 51, 255}));
    feed(term, "\033_Ga=T,i=24,q=2,f=24,s=1,v=1,o=z,C=1;eJz7z1APAAN/AX8=\033\\");
    frame = snapshot(term, 0);
    assert(frame->images.size() == 2 && frame->images[1].image->pixels == (std::vector<uint8_t>{255, 0, 127, 255}));
    feed(term, "\033_Ga=d,d=A;\033\\");
    assert(snapshot(term, 0)->images.empty());

    feed(term, "\033[14t\033[16t\033[18t");
    assert(term.output == "\033[4;500;1000t\033[6;20;10t\033[8;25;100t");
    term.output.clear();

    feed(term, "\033[3;3H\033_Gi=10,a=T,s=1,v=1,c=2,r=3,f=24;/wAA\033\\X");
    frame = snapshot(term, 0);
    assert(frame->images.size() == 1 && frame->images[0].row == 2 && frame->images[0].column == 2);
    assert((*frame->rows[5])[4][0] == 'X');
}

static void checkAlternateScreenResize() {
    const auto id = Java_com_w57736e_walden_terminal_TerminalBuffer_create(nullptr, nullptr);
    auto &term = *handle(id);
    const auto resize = [id](int rows, int cols) {
        Java_com_w57736e_walden_terminal_TerminalBuffer_resizeScreen(nullptr, nullptr, id, rows, cols);
    };
    resize(4, 8);
    feed(term, "\033[44mM\033[0m\033[?1049h\033[48;2;132;175;82m\033[2J");
    resize(4, 14);
    auto frame = snapshot(term, 0);
    assert(static_cast<uint32_t>((*frame->rows[0])[13][7]) == 0xff84af52);
    feed(term, "\033[?1049l");
    frame = snapshot(term, 0);
    assert(!frame->header[10] && (*frame->rows[0])[0][0] == 'M');
    VTermColor blue;
    vterm_color_indexed(&blue, 4);
    const auto primaryColor = argb(term.screen, blue);
    assert((*frame->rows[0])[0][7] == primaryColor);
    assert((*frame->rows[0])[13][7] == 0 && (*frame->rows[3])[13][7] == 0);

    feed(term, "\033[44m\033[?1049h\033[41m\033[2J");
    resize(4, 16);
    feed(term, "\033[?1049l");
    frame = snapshot(term, 0);
    assert((*frame->rows[0])[15][7] == primaryColor);

    // When shrinking an inactive primary screen, archive the primary rows that fell off the top.
    feed(term, "\033[0m\033[1;1HMAIN\033[2;1HMAIN\033[3;1HMAIN\033[4;1HMAIN"
               "\033[?1049h\033[1;1HALT\033[2;1HALT\033[3;1HALT\033[4;1HALT");
    resize(2, 5);
    feed(term, "\033[?1049l");
    assert(!term.history.empty());
    for (const auto &row : term.history)
        assert(row.cells[0].chars[0] == 'M');

    Java_com_w57736e_walden_terminal_TerminalBuffer_destroy(nullptr, nullptr, id);
}

static void checkScrollbackReuse() {
    const auto id = Java_com_w57736e_walden_terminal_TerminalBuffer_create(nullptr, nullptr);
    auto &term = *handle(id);
    Java_com_w57736e_walden_terminal_TerminalBuffer_resizeScreen(nullptr, nullptr, id, 4, 12);
    for (int i = 0; i < 12; ++i) feed(term, "history\r\n");
    auto before = snapshot(term, 4);
    auto after = snapshot(term, 3);
    assert(before->historyIds[1] == after->historyIds[0]);
    assert(before->rows[1] == after->rows[0]);

    ++term.paletteRevision;
    ++term.revision;
    assert(snapshot(term, 3)->rows[0] != after->rows[0]);
    Java_com_w57736e_walden_terminal_TerminalBuffer_destroy(nullptr, nullptr, id);
}

static void benchmark(Terminal &term) {
    using Clock = std::chrono::steady_clock;
    constexpr int rows = 80, columns = 240, frames = 600;
    Java_com_w57736e_walden_terminal_TerminalBuffer_resizeScreen(nullptr, nullptr, reinterpret_cast<intptr_t>(&term), rows, columns);
    std::vector<long long> full, dirty;
    int checksum = 0;
    std::vector<Cell> previous(rows * columns);
    for (int i = 0; i < frames; ++i) {
        feed(term, i % 2 == 0 ? "\033[1;1Halpha" : "\033[1;1Hbravo");
        auto now = Clock::now();
        for (int row = 0; row < rows; ++row) {
            for (int col = 0; col < columns; ++col) {
                VTermScreenCell cell{};
                vterm_screen_get_cell(term.screen, {row, col}, &cell);
                previous[row * columns + col] = convertCell(term, cell);
            }
        }
        full.push_back(std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - now).count());
        now = Clock::now();
        const auto frame = snapshot(term, 0);
        dirty.push_back(std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - now).count());
        checksum += (*frame->rows[0])[0][0] + previous[0][0];
    }
    assert(checksum > 0);
    std::sort(full.begin(), full.end());
    std::sort(dirty.begin(), dirty.end());
    std::cout << "80x240, one changed row: full grid " << full[frames / 2] / 1000.f << " us median, "
        << full[frames * 95 / 100] / 1000.f << " us p95; dirty snapshot " << dirty[frames / 2] / 1000.f
        << " us median, " << dirty[frames * 95 / 100] / 1000.f << " us p95\n";
}

static void checkTextSelection() {
    const auto id = Java_com_w57736e_walden_terminal_TerminalBuffer_create(nullptr, nullptr);
    auto &term = *handle(id);
    Java_com_w57736e_walden_terminal_TerminalBuffer_resizeScreen(nullptr, nullptr, id, 3, 16);
    feed(term, "alpha_1 中e\xcc\x81\r\nsecond line");
    assert((selectionBounds(SelectionGrid(term), 0, 3, true) == std::pair{0, 7}));
    assert((selectionBounds(SelectionGrid(term), 0, 9, true) == std::pair{8, 10}));
    assert(selectionText(SelectionGrid(term), 0, 8, 0, 11) == "中e\xcc\x81");
    assert(selectionText(SelectionGrid(term), 0, 8, 1, 6) == "中e\xcc\x81\nsecond");
    feed(term, "\r\nthird\r\nfourth");
    assert(term.line_serial == 1);
    assert(selectionText(SelectionGrid(term), 0, 0, 1, 6) == "alpha_1 中e\xcc\x81\nsecond");
    assert(!selectionText(SelectionGrid(term), -1, 0, 1, 6));
    feed(term, "\033[?2004h");
    vterm_keyboard_start_paste(term.term);
    vterm_keyboard_end_paste(term.term);
    assert(term.output == "\033[200~\033[201~");
    Java_com_w57736e_walden_terminal_TerminalBuffer_destroy(nullptr, nullptr, id);
}

int main() {
    checkTextSelection();
    checkAlternateScreenResize();
    checkScrollbackReuse();
    const auto id = Java_com_w57736e_walden_terminal_TerminalBuffer_create(nullptr, nullptr);
    auto &term = *handle(id);
    runChecks(term);
    benchmark(term);
    Java_com_w57736e_walden_terminal_TerminalBuffer_destroy(nullptr, nullptr, id);
    std::cout << "Native terminal protocol checks passed\n";
}
