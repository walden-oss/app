#pragma once

#include "terminal_graphics.h"

#include <array>
#include <jni.h>
#include <memory>
#include <vector>

namespace walden::terminal {
constexpr int cellFields = 12;
constexpr int frameHeader = 13;
using Cell = std::array<int, cellFields>;

struct Frame {
    std::array<int, frameHeader> header;
    std::vector<std::shared_ptr<const std::vector<Cell>>> rows;
    std::vector<Placement> images;
    std::vector<uint64_t> historyIds;
    uint64_t paletteRevision = 0;
};

struct Viewport {
    float left, top, right, bottom;
    float cellWidth, lineHeight, baseline, radius, stroke;
    uint32_t focusColor;
    int pixelWidth, pixelHeight, fontGeneration;
    bool cursor, focusRing;
    int selectionStart, selectionEnd;
    uint32_t selectionColor;
    bool operator==(const Viewport &) const = default;
};

void submit(JNIEnv *env, jlong renderer, std::shared_ptr<const Frame> frame, const Viewport &view);
}
