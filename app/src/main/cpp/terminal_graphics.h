#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

namespace walden::terminal {
struct Image {
    uint32_t id;
    uint32_t version;
    uint32_t number;
    int width;
    int height;
    bool premultiplied = false;
    std::vector<uint8_t> pixels;
};

struct Placement {
    std::shared_ptr<const Image> image;
    uint32_t id;
    int row, column;
    bool alternate;
    int x, y, width, height;
    int cellX, cellY, columns, rows, z;
};

struct ImageRect { float x, y, width, height; };
ImageRect imageRect(const Placement &item, float cellWidth, float lineHeight);
int imageLayer(const Placement &item);

struct CursorAdvance { int rows = 0, columns = 0; };

class Graphics {
public:
    CursorAdvance process(std::string_view data, int row, int column, bool alternate, int cellWidth, int cellHeight,
                std::string &reply);
    void clearScreen(bool alternate);
    void prune(int oldestRow);
    const std::vector<Placement> &placements() const { return visible; }

private:
    uint32_t nextId = 1;
    std::string transferHeader;
    std::string transferData;
    std::vector<std::shared_ptr<const Image>> images;
    std::vector<Placement> visible;
};
}
