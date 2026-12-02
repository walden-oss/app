#include "terminal_renderer.h"

#include <android/bitmap.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <time.h>
#include <mutex>
#include <thread>
#include <unordered_map>

namespace walden::terminal {
namespace {
constexpr int atlasSize = 2048;
constexpr int maxAtlasPages = 4;
constexpr int horizontalPadding = 1;

struct Vertex {
    float x, y, u, v;
    float red, green, blue, alpha;
};

struct Rect {
    float x, y, w, h;
};

void quad(std::vector<Vertex> &vertices, Rect area, Rect uv, uint32_t rgba) {
    if (area.w <= 0 || area.h <= 0) return;
    const float red = (rgba >> 16 & 255) / 255.f;
    const float green = (rgba >> 8 & 255) / 255.f;
    const float blue = (rgba & 255) / 255.f;
    const float alpha = (rgba >> 24) / 255.f;
    auto v = [&](float x, float y, float u, float t) {
        return Vertex{x, y, u, t, red, green, blue, alpha};
    };
    const auto a = v(area.x, area.y, uv.x, uv.y);
    const auto b = v(area.x + area.w, area.y, uv.x + uv.w, uv.y);
    const auto c = v(area.x, area.y + area.h, uv.x, uv.y + uv.h);
    const auto d = v(area.x + area.w, area.y + area.h, uv.x + uv.w, uv.y + uv.h);
    vertices.insert(vertices.end(), {a, b, c, b, d, c});
}

GLuint shader(GLenum kind, const char *source) {
    const auto id = glCreateShader(kind);
    glShaderSource(id, 1, &source, nullptr);
    glCompileShader(id);
    GLint ok = 0;
    glGetShaderiv(id, GL_COMPILE_STATUS, &ok);
    if (ok) return id;
    glDeleteShader(id);
    return 0;
}

constexpr auto vertexSource = R"glsl(#version 300 es
layout(location=0) in vec4 rectangle;
layout(location=1) in vec4 tint;
uniform vec2 screen;
out vec2 coords;
out vec4 ink;
out vec2 pixel;
void main() {
    pixel = rectangle.xy;
    gl_Position = vec4(2. * pixel.x / screen.x - 1., 1. - 2. * pixel.y / screen.y, 0., 1.);
    coords = rectangle.zw;
    ink = tint;
}
)glsl";

constexpr auto fragmentSource = R"glsl(#version 300 es
precision highp float;
in vec2 coords;
in vec4 ink;
in vec2 pixel;
uniform vec2 screen;
uniform vec2 clipCorners;
uniform int mode;
uniform sampler2D tile;
out vec4 color;
void main() {
    float radius = clipCorners.x;
    vec2 distanceToCorner = abs(pixel - screen * .5) - (screen * .5 - radius);
    float outside = length(max(vec2(0.), distanceToCorner)) + min(max(distanceToCorner.x,distanceToCorner.y),0.) - radius;
    float clip = 1. - smoothstep(-.5, .5, outside);
    if (mode == 4) clip *= smoothstep(-.5, .5, outside + clipCorners.y);
    if (clip <= 0.) discard;
    vec4 texel = mode == 0 || mode == 4 ? vec4(1.) : texture(tile, coords);
    if (mode == 1) color = vec4(ink.rgb * texel.a * ink.a, texel.a * ink.a);
    else if (mode == 2) color = texel;
    else color = vec4(ink.rgb * texel.rgb * ink.a * texel.a, ink.a * texel.a);
    color *= clip;
}
)glsl";

struct Key {
    std::array<int, 6> codepoints;
    int style, span;
    bool operator==(const Key &) const = default;
};
struct KeyHash {
    size_t operator()(const Key &key) const {
        size_t hash = key.style + 11 * key.span;
        for (const auto cp : key.codepoints) hash = hash * 16777619u ^ static_cast<unsigned>(cp);
        return hash;
    }
};
struct Glyph {
    int page = -1;
    Rect coords{};
    bool colored = false;
};
struct Atlas {
    GLuint texture = 0;
    int x = 0, y = 0, height = 0;
};
struct ImageTexture {
    std::weak_ptr<const Image> image;
    GLuint texture;
};

using GlyphBatches = std::array<std::array<std::vector<Vertex>, 2>, maxAtlasPages>;

struct GridStyle {
    float left, top, cellWidth, lineHeight, stroke;
    int background, foreground, cursorColor;
    bool operator==(const GridStyle &) const = default;
};

struct CachedRow {
    std::shared_ptr<const std::vector<Cell>> cells;
    int cursor = -1, cursorShape = 0;
    std::vector<Vertex> solids, lines;
    GlyphBatches glyphs;
};

class Painter {
public:
    explicit Painter(JNIEnv *env, jobject rasterizer) : env(env), rasterizer(rasterizer) {}
    bool init();
    void draw(const Frame &frame, const Viewport &view, int width, int height);

private:
    void drawBatch(int mode, GLuint texture, std::vector<Vertex> &vertices);
    Glyph glyph(const Cell &cell);
    GLuint imageTexture(const std::shared_ptr<const Image> &image);
    void drawImages(const Frame &frame, const Viewport &view, int layer);
    void grid(const Frame &frame, const Viewport &view, int width, int height);
    void resetGlyphs();

    JNIEnv *env;
    jobject rasterizer;
    jmethodID rasterize = nullptr;
    GLuint program = 0, buffer = 0, vao = 0;
    GLint screenUniform = -1, cornersUniform = -1, modeUniform = -1;
    int generation = -1;
    bool fullAtlas = false;
    std::vector<Atlas> atlases;
    std::unordered_map<Key, Glyph, KeyHash> glyphs;
    std::unordered_map<const Image *, ImageTexture> textures;
    std::vector<Vertex> solids;
    std::vector<Vertex> lines;
    GlyphBatches glyphBatches;
    GridStyle gridStyle{};
    std::vector<CachedRow> rowGeometry;
};

bool Painter::init() {
    const auto vs = shader(GL_VERTEX_SHADER, vertexSource);
    const auto fs = shader(GL_FRAGMENT_SHADER, fragmentSource);
    if (!vs || !fs) return false;
    program = glCreateProgram();
    glAttachShader(program, vs);
    glAttachShader(program, fs);
    glLinkProgram(program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &ok);
    if (!ok) return false;
    glUseProgram(program);
    screenUniform = glGetUniformLocation(program, "screen");
    cornersUniform = glGetUniformLocation(program, "clipCorners");
    modeUniform = glGetUniformLocation(program, "mode");
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glGenBuffers(1, &buffer);
    glBindBuffer(GL_ARRAY_BUFFER, buffer);
    glVertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, sizeof(Vertex), nullptr);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void *>(4 * sizeof(float)));
    glEnableVertexAttribArray(0);
    glEnableVertexAttribArray(1);
    glEnable(GL_BLEND);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    const auto cls = env->GetObjectClass(rasterizer);
    rasterize = env->GetMethodID(cls, "rasterize", "(IIIIIIIII)Landroid/graphics/Bitmap;");
    env->DeleteLocalRef(cls);
    return rasterize != nullptr;
}

void Painter::drawBatch(int mode, GLuint texture, std::vector<Vertex> &vertices) {
    if (vertices.empty()) return;
    glUniform1i(modeUniform, mode);
    glBindTexture(GL_TEXTURE_2D, texture);
    glBufferData(GL_ARRAY_BUFFER, vertices.size() * sizeof(Vertex), vertices.data(), GL_STREAM_DRAW);
    glDrawArrays(GL_TRIANGLES, 0, vertices.size());
    vertices.clear();
}

GLuint newTexture(int width, int height, const void *pixels) {
    GLuint texture = 0;
    glGenTextures(1, &texture);
    glBindTexture(GL_TEXTURE_2D, texture);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    if (!pixels) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        // Clear the atlas gutters before linear sampling can reach newly allocated texels.
        GLuint framebuffer;
        glGenFramebuffers(1, &framebuffer);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        const bool scissor = glIsEnabled(GL_SCISSOR_TEST);
        glDisable(GL_SCISSOR_TEST);
        glClear(GL_COLOR_BUFFER_BIT);
        if (scissor) glEnable(GL_SCISSOR_TEST);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDeleteFramebuffers(1, &framebuffer);
    }
    return texture;
}

void Painter::resetGlyphs() {
    for (auto &atlas : atlases) glDeleteTextures(1, &atlas.texture);
    glyphs.clear();
    atlases.clear();
    rowGeometry.clear();
    fullAtlas = false;
}

Glyph Painter::glyph(const Cell &cell) {
    Key key{{cell[0], cell[1], cell[2], cell[3], cell[4], cell[5]}, cell[8] & 5, std::clamp(cell[9], 1, 2)};
    if (const auto hit = glyphs.find(key); hit != glyphs.end()) return hit->second;
    if (fullAtlas) return {};
    const auto bitmap = env->CallObjectMethod(rasterizer, rasterize, generation, key.style, key.span,
        cell[0], cell[1], cell[2], cell[3], cell[4], cell[5]);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return {};
    }
    if (!bitmap) return {};
    AndroidBitmapInfo info{};
    void *pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width + 2 > static_cast<uint32_t>(atlasSize) ||
        info.height + 2 > static_cast<uint32_t>(atlasSize) ||
        AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        env->DeleteLocalRef(bitmap);
        return {};
    }

    Glyph result{};
    if (atlases.empty()) atlases.push_back({newTexture(atlasSize, atlasSize, nullptr)});
    const int width = info.width;
    const int height = info.height;
    Atlas *page = &atlases.back();
    if (page->x + width + 2 > atlasSize) {
        page->x = 0;
        page->y += page->height;
        page->height = 0;
    }
    if (page->y + height + 2 > atlasSize) {
        if (atlases.size() == static_cast<size_t>(maxAtlasPages)) fullAtlas = true;
        else {
            atlases.push_back({newTexture(atlasSize, atlasSize, nullptr)});
            page = &atlases.back();
        }
    }
    if (!fullAtlas) {
        const int x = page->x + horizontalPadding;
        const int y = page->y + horizontalPadding;
        glBindTexture(GL_TEXTURE_2D, page->texture);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, info.stride / 4);
        glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        const auto *rgba = static_cast<const uint8_t *>(pixels);
        for (int row = 0; row < height && !result.colored; ++row) {
            const auto *p = rgba + row * info.stride;
            for (int col = 0; col < width; ++col, p += 4) {
                if (p[3] && (p[0] != p[1] || p[1] != p[2])) {
                    result.colored = true;
                    break;
                }
            }
        }
        result.page = atlases.size() - 1;
        result.coords = {static_cast<float>(x) / atlasSize, static_cast<float>(y) / atlasSize,
            static_cast<float>(width) / atlasSize, static_cast<float>(height) / atlasSize};
        page->x += width + 2;
        page->height = std::max(page->height, height + 2);
        glyphs.emplace(key, result);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    env->DeleteLocalRef(bitmap);
    return result;
}

GLuint Painter::imageTexture(const std::shared_ptr<const Image> &image) {
    if (const auto found = textures.find(image.get()); found != textures.end()) return found->second.texture;
    const auto texture = newTexture(image->width, image->height, image->pixels.data());
    textures.emplace(image.get(), ImageTexture{image, texture});
    return texture;
}

void Painter::drawImages(const Frame &frame, const Viewport &view, int layer) {
    for (const auto &item : frame.images) {
        if (imageLayer(item) != layer) continue;
        const auto destination = imageRect(item, view.cellWidth, view.lineHeight);
        const auto &image = item.image;
        quad(solids, {view.left + destination.x, view.top + destination.y, destination.width, destination.height},
            {static_cast<float>(item.x) / image->width, static_cast<float>(item.y) / image->height,
            static_cast<float>(item.width) / image->width, static_cast<float>(item.height) / image->height}, 0xffffffffu);
        drawBatch(image->premultiplied ? 2 : 3, imageTexture(image), solids);
    }
}

void underline(std::vector<Vertex> &target, int style, float x, float y, float span, float height, float stroke,
               uint32_t ink) {
    const float baseline = y + height - 2.5f * stroke;
    if (style == 1 || style == 2) {
        quad(target, {x, baseline, span, stroke}, {}, ink);
        if (style == 2) quad(target, {x, baseline + 1.5f * stroke, span, stroke}, {}, ink);
        return;
    }
    const float step = style == 5 ? 7.f * stroke : style == 4 ? 3.f * stroke : 1.f;
    const float length = style == 5 ? 4.f * stroke : style == 4 ? stroke : 1.15f;
    for (float p = 0; p < span; p += step) {
        const float ripple = style == 3 ? std::sin((x + p) * 1.6f / stroke) * stroke : 0.f;
        quad(target, {x + p, baseline + ripple, std::min(length, span - p), stroke}, {}, ink);
    }
}

void Painter::grid(const Frame &frame, const Viewport &view, int width, int height) {
    const auto &h = frame.header;
    const int rows = h[3], columns = h[4];
    const auto color = [&](int value) -> uint32_t { return value == 0 ? h[8] : value == 1 ? h[7] : value; };
    auto cell = [&](int row, int column) -> const Cell & { return (*frame.rows[row])[column]; };
    int cursorColumn = h[1];
    if (h[0] >= 0 && h[0] < rows && cursorColumn > 0 && cursorColumn < columns &&
        cell(h[0], cursorColumn)[0] == -1 && cell(h[0], cursorColumn - 1)[9] > 1) --cursorColumn;

    if (h[10]) {
        const auto bgAt = [&](int row, int column) {
            const auto &current = cell(row, column);
            return color(current[0] == -1 && column > 0 ? cell(row, column - 1)[7] : current[7]);
        };
        for (int row = 0; row < rows; ++row) {
            const float y = view.top + row * view.lineHeight;
            const float end = view.left + columns * view.cellWidth;
            quad(solids, {0, y, view.left, view.lineHeight}, {}, bgAt(row, 0));
            quad(solids, {end, y, width - end, view.lineHeight}, {}, bgAt(row, columns - 1));
        }
        const float end = view.top + rows * view.lineHeight;
        for (int column = 0; column < columns; ++column) {
            const float x = column ? view.left + column * view.cellWidth : 0;
            const float right = column == columns - 1 ? width : view.left + (column + 1) * view.cellWidth;
            quad(solids, {x, 0, right - x, view.top}, {}, bgAt(0, column));
            quad(solids, {x, end, right - x, height - end}, {}, bgAt(rows - 1, column));
        }
        drawBatch(0, 0, solids);
    }

    glEnable(GL_SCISSOR_TEST);
    const int left = std::clamp(static_cast<int>(view.left), 0, width);
    const int bottom = std::clamp(height - static_cast<int>(std::ceil(view.bottom)), 0, height);
    glScissor(left, bottom, std::max(0, std::min(width, static_cast<int>(std::ceil(view.right))) - left),
        std::max(0, height - std::max(0, static_cast<int>(view.top)) - bottom));
    drawImages(frame, view, -1);
    const GridStyle style{view.left, view.top, view.cellWidth, view.lineHeight, view.stroke, h[8], h[7], h[9]};
    const bool restyle = style != gridStyle;
    gridStyle = style;
    rowGeometry.resize(rows);
    const auto append = [](auto& batch, const auto& row) { batch.insert(batch.end(), row.begin(), row.end()); };
    for (int row = 0; row < rows; ++row) {
        auto& cached = rowGeometry[row];
        const int rowCursor = view.cursor && h[0] == row ? cursorColumn : -1;
        const int shape = rowCursor < 0 ? 0 : h[5];
        if (restyle || cached.cells != frame.rows[row] || cached.cursor != rowCursor || cached.cursorShape != shape) {
            cached.cells = frame.rows[row];
            cached.cursor = rowCursor;
            cached.cursorShape = shape;
            cached.solids.clear();
            cached.lines.clear();
            for (auto& page : cached.glyphs) for (auto& batch : page) batch.clear();
            const float y = view.top + row * view.lineHeight;
            for (int column = 0; column < columns; ++column) {
                const auto &c = cell(row, column);
                if (column && c[0] == -1 && cell(row, column - 1)[9] > 1) continue;
                const float x = view.left + column * view.cellWidth;
                const float span = view.cellWidth * std::clamp(c[9], 1, 2);
                const bool cursor = rowCursor == column;
                const bool block = cursor && h[5] == 1;
                const auto bg = color(c[7]);
                const auto fg = block ? bg : color(c[6]);
                const auto background = block ? static_cast<uint32_t>(h[9]) : bg;
                if (background != static_cast<uint32_t>(h[8]))
                    quad(cached.solids, {x, y, span, view.lineHeight}, {}, background);
                if (c[0] > 32 && !(c[8] & 16)) {
                    const auto marks = glyph(c);
                    if (marks.page >= 0)
                        quad(cached.glyphs[marks.page][marks.colored], {x, y, span, view.lineHeight}, marks.coords, fg);
                }
                if (!(c[8] & 16)) {
                    const float stroke = std::max(1.f, view.stroke * .5f);
                    const int style = c[8] >> 5 & 7;
                    if (style || c[11])
                        underline(lines, style ? style : 1, x, y, span, view.lineHeight, stroke, c[10] > 1 || c[10] < 0 ? color(c[10]) : fg);
                    if (c[8] & 8) quad(cached.lines, {x, y + view.lineHeight * .49f, span, stroke}, {}, fg);
                }
                if (cursor && !block) {
                    const Rect shape = h[5] == 2 ? Rect{x, y + view.lineHeight - view.stroke, span, view.stroke}
                        : Rect{x, y, view.stroke, view.lineHeight};
                    quad(cached.lines, shape, {}, h[9]);
                }
            }
        }
        append(solids, cached.solids);
        append(lines, cached.lines);
        for (size_t page = 0; page < atlases.size(); ++page)
            for (size_t kind = 0; kind < 2; ++kind) append(glyphBatches[page][kind], cached.glyphs[page][kind]);
    }
    drawBatch(0, 0, solids);
    drawImages(frame, view, 0);
    for (size_t page = 0; page < atlases.size(); ++page) {
        drawBatch(1, atlases[page].texture, glyphBatches[page][0]);
        drawBatch(2, atlases[page].texture, glyphBatches[page][1]);
    }
    drawBatch(0, 0, lines);
    drawImages(frame, view, 1);
    if (view.selectionStart < view.selectionEnd && view.selectionColor) {
        const int firstRow = view.selectionStart / columns;
        const int lastRow = (view.selectionEnd - 1) / columns;
        for (int row = firstRow; row <= lastRow; ++row) {
            const int begin = std::max(0, view.selectionStart - row * columns);
            const int end = std::min(columns, view.selectionEnd - row * columns);
            quad(solids, {view.left + begin * view.cellWidth, view.top + row * view.lineHeight,
                (end - begin) * view.cellWidth, view.lineHeight}, {}, view.selectionColor);
        }
        drawBatch(0, 0, solids);
    }
    glDisable(GL_SCISSOR_TEST);
}

void Painter::draw(const Frame &frame, const Viewport &view, int width, int height) {
    if (generation != view.fontGeneration || fullAtlas) {
        resetGlyphs();
        generation = view.fontGeneration;
    }
    for (auto it = textures.begin(); it != textures.end();) {
        if (it->second.image.expired()) {
            glDeleteTextures(1, &it->second.texture);
            it = textures.erase(it);
        } else ++it;
    }
    glViewport(0, 0, width, height);
    glUniform2f(screenUniform, width, height);
    glUniform2f(cornersUniform, view.radius, view.stroke);
    glClearColor(0, 0, 0, 0);
    glClear(GL_COLOR_BUFFER_BIT);
    const Rect full{0, 0, static_cast<float>(width), static_cast<float>(height)};
    quad(solids, full, {}, frame.header[8]);
    drawBatch(0, 0, solids);
    grid(frame, view, width, height);
    if (view.focusRing) {
        quad(solids, full, {}, view.focusColor);
        drawBatch(4, 0, solids);
    }
}

struct EglWindow {
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;

    EGLConfig config = nullptr;
    EGLint visual = 0;

    bool init(ANativeWindow *window, int width, int height) {
        static const auto terminalDisplay = [] {
            auto candidate = eglGetDisplay(EGL_DEFAULT_DISPLAY);
            return candidate != EGL_NO_DISPLAY && eglInitialize(candidate, nullptr, nullptr) ? candidate : EGL_NO_DISPLAY;
        }();
        display = terminalDisplay;
        if (display == EGL_NO_DISPLAY) return false;
        EGLint count = 0;
        const EGLint configAttrs[]{EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        if (!eglChooseConfig(display, configAttrs, &config, 1, &count) || count == 0 ||
            !eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_ID, &visual)) return false;
        const EGLint ctxAttrs[]{EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctxAttrs);
        return context != EGL_NO_CONTEXT && resize(window, width, height);
    }

    bool resize(ANativeWindow *window, int width, int height) {
        if (surface != EGL_NO_SURFACE) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            eglDestroySurface(display, surface);
            surface = EGL_NO_SURFACE;
        }
        if (ANativeWindow_setBuffersGeometry(window, width, height, visual)) return false;
        surface = eglCreateWindowSurface(display, config, window, nullptr);
        if (surface == EGL_NO_SURFACE || !eglMakeCurrent(display, surface, surface, context)) return false;
        EGLint actualWidth = 0, actualHeight = 0;
        return eglQuerySurface(display, surface, EGL_WIDTH, &actualWidth) &&
            eglQuerySurface(display, surface, EGL_HEIGHT, &actualHeight) &&
            actualWidth == width && actualHeight == height;
    }

    ~EglWindow() {
        if (display == EGL_NO_DISPLAY) return;
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        // Other Walden EGL renderers share the default Android display.
        eglReleaseThread();
    }
};

struct Renderer {
    JavaVM *vm = nullptr;
    jobject rasterizer = nullptr;
    ANativeWindow *window = nullptr;
    std::thread thread;
    std::mutex mutex;
    std::condition_variable wake;
    bool stopping = false;
    std::atomic<int64_t> readyAt{0};
    unsigned sizeRevision = 0;
    std::shared_ptr<const Frame> ready;
    Viewport view{};
    int width, height, initialWidth, initialHeight;
    int queuedWidth = 0, queuedHeight = 0;
    std::weak_ptr<const Frame> submitted;

    void run();
};

void Renderer::run() {
    JNIEnv *env = nullptr;
    if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
        readyAt = -1;
        return;
    }
    {
        EglWindow egl;
        Painter painter(env, rasterizer);
        int currentW = initialWidth, currentH = initialHeight;
        const auto presentationTime = reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(
            eglGetProcAddress("eglPresentationTimeANDROID"));
        if (egl.init(window, currentW, currentH) && painter.init()) {
            unsigned presentedRevision = ~0U;
            for (;;) {
                std::shared_ptr<const Frame> frame;
                Viewport geometry{};
                int w, h;
                unsigned revision;
                {
                    std::unique_lock lock(mutex);
                    wake.wait(lock, [&] { return stopping || ready; });
                    if (stopping) break;
                    frame = std::move(ready);
                    geometry = view;
                    w = width;
                    h = height;
                    revision = sizeRevision;
                }
                if (w <= 0 || h <= 0 || geometry.pixelWidth != w || geometry.pixelHeight != h) continue;
                if (currentW != w || currentH != h) {
                    if (!egl.resize(window, w, h)) break;
                    currentW = w;
                    currentH = h;
                }
                painter.draw(*frame, geometry, w, h);
                if (presentedRevision == revision) {
                    if (!eglSwapBuffers(egl.display, egl.surface)) break;
                    continue;
                }
                timespec now{};
                clock_gettime(CLOCK_MONOTONIC, &now);
                const int64_t stamp = static_cast<int64_t>(now.tv_sec) * 1000000000 + now.tv_nsec;
                if (presentationTime) presentationTime(egl.display, egl.surface, stamp);
                if (!eglSwapBuffers(egl.display, egl.surface)) break;
                std::lock_guard lock(mutex);
                if (sizeRevision != revision) continue;
#ifndef NDEBUG
                __android_log_print(ANDROID_LOG_INFO, "WaldenTerminal", "GLES terminal surface ready: %dx%d", w, h);
#endif
                readyAt = stamp;
                presentedRevision = revision;
            }
        } else {
            __android_log_print(ANDROID_LOG_WARN, "WaldenTerminal", "GLES surface unavailable; using the Android View renderer");
        }
    }
    {
        std::lock_guard lock(mutex);
        readyAt = -1;
    }
    vm->DetachCurrentThread();
}

Renderer *rendererAt(jlong value) { return reinterpret_cast<Renderer *>(static_cast<intptr_t>(value)); }
}

void submit(JNIEnv *, jlong handle, std::shared_ptr<const Frame> frame, const Viewport &view) {
    auto *renderer = rendererAt(handle);
    if (!renderer) return;
    {
        std::lock_guard lock(renderer->mutex);
        if (renderer->readyAt < 0 || renderer->width != view.pixelWidth || renderer->height != view.pixelHeight) return;
        if (renderer->submitted.lock() == frame && renderer->view == view &&
            renderer->queuedWidth == renderer->width && renderer->queuedHeight == renderer->height) return;
        renderer->submitted = frame;
        renderer->ready = std::move(frame);
        renderer->view = view;
        renderer->queuedWidth = renderer->width;
        renderer->queuedHeight = renderer->height;
    }
    renderer->wake.notify_one();
}
}

using namespace walden::terminal;

extern "C" JNIEXPORT jlong JNICALL
Java_com_w57736e_walden_terminal_TerminalGpuSurface_attach(JNIEnv *env, jobject, jobject surface, jobject font, jint w, jint h) {
    auto host = std::make_unique<Renderer>();
    host->window = ANativeWindow_fromSurface(env, surface);
    if (!host->window) return 0;
    env->GetJavaVM(&host->vm);
    host->rasterizer = env->NewGlobalRef(font);
    host->initialWidth = host->width = w;
    host->initialHeight = host->height = h;
    host->thread = std::thread([renderer = host.get()] { renderer->run(); });
    return reinterpret_cast<intptr_t>(host.release());
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalGpuSurface_resize(JNIEnv *, jobject, jlong value, jint w, jint h) {
    auto *host = rendererAt(value);
    std::lock_guard lock(host->mutex);
    if (host->width == w && host->height == h) return;
    host->width = w;
    host->height = h;
    host->ready.reset();
    host->submitted.reset();
    if (host->readyAt >= 0) host->readyAt = 0;
    ++host->sizeRevision;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_w57736e_walden_terminal_TerminalGpuSurface_readyAt(JNIEnv *, jobject, jlong value) {
    return rendererAt(value)->readyAt.load(std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_terminal_TerminalGpuSurface_detach(JNIEnv *, jobject, jlong value) {
    std::unique_ptr<Renderer> host(rendererAt(value));
    {
        std::lock_guard lock(host->mutex);
        host->stopping = true;
    }
    host->wake.notify_one();
    // TextureView tears its consumer down immediately. Joining here could block UI on BufferQueue.
    std::thread([host = std::move(host)] {
        host->thread.join();
        JNIEnv *threadEnv = nullptr;
        if (host->vm->AttachCurrentThread(&threadEnv, nullptr) == JNI_OK) {
            threadEnv->DeleteGlobalRef(host->rasterizer);
            host->vm->DetachCurrentThread();
        }
        ANativeWindow_release(host->window);
    }).detach();
}
