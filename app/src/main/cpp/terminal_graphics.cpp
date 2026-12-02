#include "terminal_graphics.h"

#include <android/imagedecoder.h>
#include <android/bitmap.h>
#include <zlib.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <charconv>
#include <cstdlib>
#include <limits>
#include <numeric>
#include <unordered_map>

namespace walden::terminal {
namespace {
std::atomic<uint32_t> imageVersion{1};
constexpr size_t transferLimit = 24 * 1024 * 1024;
constexpr size_t imageLimit = 16 * 1024 * 1024;
constexpr size_t cacheLimit = 64 * 1024 * 1024;
constexpr int dimensionLimit = 4096;
constexpr size_t placementLimit = 512;

// Command headers are short and their keys are one ASCII character.
using Command = std::unordered_map<char, std::string_view>;
Command readCommand(std::string_view header) {
    Command result;
    while (header.size() >= 3 && header[1] == '=') {
        const auto comma = header.find(',');
        result[header[0]] = header.substr(2, comma == header.npos ? comma : comma - 2);
        if (comma == header.npos) break;
        header.remove_prefix(comma + 1);
    }
    return result;
}

int number(const Command &cmd, char key, int fallback = 0) {
    const auto field = cmd.find(key);
    if (field == cmd.end()) return fallback;
    const auto value = field->second;
    int result = 0;
    const auto parsed = std::from_chars(value.data(), value.data() + value.size(), result);
    return parsed.ec == std::errc{} && parsed.ptr == value.data() + value.size() ? result : fallback;
}

char option(const Command &cmd, char key, char fallback) {
    const auto field = cmd.find(key);
    return field != cmd.end() && field->second.size() == 1 ? field->second[0] : fallback;
}

bool base64(std::string_view input, std::vector<uint8_t> &result) {
    constexpr auto table = [] {
        std::array<int8_t, 128> values{};
        values.fill(-1);
        for (int i = 0; i < 26; ++i) {
            values['A' + i] = i;
            values['a' + i] = i + 26;
        }
        for (int i = 0; i < 10; ++i) values['0' + i] = i + 52;
        values['+'] = 62;
        values['/'] = 63;
        return values;
    }();
    result.reserve(input.size() / 4 * 3 + 2);
    uint32_t bits = 0;
    int width = 0;
    bool padding = false;
    for (unsigned char c : input) {
        if (c == '=') { padding = true; continue; }
        if (padding || c >= table.size() || table[c] < 0) return false;
        bits = (bits << 6) | table[c];
        width += 6;
        if (width >= 8) {
            width -= 8;
            result.push_back(static_cast<uint8_t>(bits >> width));
        }
    }
    return width != 6;
}

bool validSize(int width, int height) {
    return width > 0 && height > 0 && width <= dimensionLimit && height <= dimensionLimit &&
        static_cast<size_t>(width) * height * 4 <= imageLimit;
}

bool decode(const Command &cmd, std::string_view payload, Image &image) {
    std::vector<uint8_t> bytes;
    if (!base64(payload, bytes) || bytes.empty()) return false;
    if (option(cmd, 'o', '-') == 'z') {
        std::vector<uint8_t> expanded(imageLimit);
        unsigned long size = expanded.size();
        if (uncompress(expanded.data(), &size, bytes.data(), bytes.size()) != Z_OK) return false;
        expanded.resize(size);
        bytes = std::move(expanded);
    }
    const int format = number(cmd, 'f', 32);
    if (format == 100) {
        constexpr std::array<uint8_t, 8> png{137, 'P', 'N', 'G', 13, 10, 26, 10};
        if (bytes.size() < png.size() || !std::equal(png.begin(), png.end(), bytes.begin())) return false;
        AImageDecoder *raw = nullptr;
        if (AImageDecoder_createFromBuffer(bytes.data(), bytes.size(), &raw) != ANDROID_IMAGE_DECODER_SUCCESS) return false;
        std::unique_ptr<AImageDecoder, decltype(&AImageDecoder_delete)> decoder(raw, AImageDecoder_delete);
        const auto *header = AImageDecoder_getHeaderInfo(raw);
        image.width = AImageDecoderHeaderInfo_getWidth(header);
        image.height = AImageDecoderHeaderInfo_getHeight(header);
        if (!validSize(image.width, image.height) ||
            AImageDecoder_setAndroidBitmapFormat(raw, ANDROID_BITMAP_FORMAT_RGBA_8888) != ANDROID_IMAGE_DECODER_SUCCESS)
            return false;
        const auto stride = static_cast<size_t>(image.width) * 4;
        image.pixels.resize(stride * image.height);
        image.premultiplied = true;
        return AImageDecoder_decodeImage(raw, image.pixels.data(), stride, image.pixels.size()) ==
            ANDROID_IMAGE_DECODER_SUCCESS;
    }
    image.width = number(cmd, 's');
    image.height = number(cmd, 'v');
    if ((format != 24 && format != 32) || !validSize(image.width, image.height)) return false;
    const auto pixels = static_cast<size_t>(image.width) * image.height;
    if (bytes.size() != pixels * (format / 8)) return false;
    if (format == 32) image.pixels = std::move(bytes);
    else {
        image.pixels.resize(pixels * 4);
        for (size_t i = 0; i < pixels; ++i) {
            std::copy_n(bytes.data() + i * 3, 3, image.pixels.data() + i * 4);
            image.pixels[i * 4 + 3] = 255;
        }
    }
    return true;
}

uint32_t identifier(const Command &cmd, char key) {
    const auto it = cmd.find(key);
    if (it == cmd.end()) return 0;
    uint32_t result = 0;
    const auto value = it->second;
    const auto parsed = std::from_chars(value.data(), value.data() + value.size(), result);
    return parsed.ec == std::errc{} && parsed.ptr == value.data() + value.size() ? result : 0;
}

void respond(const Command &cmd, uint32_t id, uint32_t imageNumber, std::string_view message, std::string &out) {
    const int quiet = number(cmd, 'q');
    if ((!id && !imageNumber) || quiet >= 2 || (quiet == 1 && message == "OK") || out.size() > 64000) return;
    out.append("\033_G");
    if (id) out.append("i=").append(std::to_string(id));
    if (imageNumber) {
        if (id) out.push_back(',');
        out.append("I=").append(std::to_string(imageNumber));
    }
    if (const auto placement = identifier(cmd, 'p')) out.append(",p=").append(std::to_string(placement));
    out.push_back(';');
    out.append(message).append("\033\\");
}
}

CursorAdvance Graphics::process(std::string_view data, int row, int column, bool alternate, int cellWidth, int cellHeight,
                      std::string &reply) {
    if (data.empty() || data.front() != 'G') return {};
    data.remove_prefix(1);
    const auto separator = data.find(';');
    auto header = data.substr(0, separator);
    if (header.size() > 256) return {};
    auto payload = separator == data.npos ? std::string_view{} : data.substr(separator + 1);
    auto cmd = readCommand(header);
    if (option(cmd, 'a', 't') == 'q' && cmd.contains('e')) {
        const auto requested = option(cmd, 'e', '-');
        const auto id = identifier(cmd, 'i');
        const bool known = requested == 't' || requested == 'T' || requested == 'p' || requested == 'd';
        if (id && number(cmd, 'q') < 2 && reply.size() < 64000) {
            reply.append("\033_Gi=").append(std::to_string(id));
            if (known) {
                reply.append(",e=").push_back(requested);
                if ((requested == 'T' || requested == 'p') && number(cmd, 'C') == 1) reply.append(",C=1");
            }
            reply.append(";OK\033\\");
        }
        return {};
    }
    if (number(cmd, 'm') || !transferHeader.empty()) {
        if (transferHeader.empty()) transferHeader.assign(header);
        if (transferData.size() + payload.size() > transferLimit) {
            transferHeader.clear();
            transferData.clear();
            return {};
        }
        transferData.append(payload);
        if (number(cmd, 'm')) return {};
        cmd = readCommand(transferHeader);
        payload = transferData;
    }
    const auto action = option(cmd, 'a', 't');
    auto imageId = identifier(cmd, 'i');
    auto imageNumber = identifier(cmd, 'I');
    const auto placementId = identifier(cmd, 'p');
    auto findImage = [&] {
        const auto found = std::find_if(images.rbegin(), images.rend(), [&](const auto &image) {
            return imageId ? image->id == imageId : imageNumber && image->number == imageNumber;
        });
        return found != images.rend() ? *found : std::shared_ptr<const Image>();
    };

    CursorAdvance cursorDisplacement;
    if (action == 'd') {
        const auto kind = option(cmd, 'd', 'a');
        const auto deleted = findImage();
        if (kind == 'a' || kind == 'A') {
            clearScreen(alternate);
            if (kind == 'A') std::erase_if(images, [&](const auto &image) {
                return std::none_of(visible.begin(), visible.end(), [&](const auto &item) { return item.image == image; });
            });
        }
        if (deleted && (kind == 'i' || kind == 'I' || kind == 'n' || kind == 'N')) {
            std::erase_if(visible, [&](const auto &item) {
                return item.image->id == deleted->id && (!placementId || item.id == placementId);
            });
            if ((kind == 'I' || kind == 'N') && !placementId) std::erase(images, deleted);
        }
    } else {
        std::shared_ptr<const Image> image;
        std::string_view status = "OK";
        if (action == 't' || action == 'T' || action == 'q') {
            if (option(cmd, 't', 'd') != 'd') status = "ENOTSUP: use direct transmission";
            else {
                auto decoded = std::make_shared<Image>();
                if (!decode(cmd, payload, *decoded)) status = "EINVAL: invalid image data";
                else if (action != 'q') {
                    if (!imageId) {
                        while (std::any_of(images.begin(), images.end(), [&](const auto &known) {
                            return known->id == nextId;
                        })) ++nextId;
                        imageId = nextId++;
                    }
                    decoded->id = imageId;
                    decoded->version = imageVersion.fetch_add(1, std::memory_order_relaxed);
                    decoded->number = imageNumber;
                    std::erase_if(visible, [&](const auto &item) { return item.image->id == imageId; });
                    std::erase_if(images, [&](const auto &item) { return item->id == imageId; });
                    size_t size = std::accumulate(images.begin(), images.end(), decoded->pixels.size(),
                        [](size_t total, const auto &item) { return total + item->pixels.size(); });
                    while (!images.empty() && (size > cacheLimit || images.size() >= 128)) {
                        const auto evicted = images.front();
                        size -= evicted->pixels.size();
                        std::erase_if(visible, [&](const auto &item) { return item.image == evicted; });
                        images.erase(images.begin());
                    }
                    image = decoded;
                    images.push_back(image);
                }
            }
        } else if (action == 'p') {
            image = findImage();
            if (!image) status = "ENOENT: image not found";
        } else status = "ENOTSUP: unsupported graphics action";

        if (image && (action == 'p' || action == 'T') && (number(cmd, 'U') || identifier(cmd, 'P')))
            status = "ENOTSUP: unsupported placement mode";
        if (image && status == "OK" && (action == 'p' || action == 'T')) {
            const int x = std::clamp(number(cmd, 'x'), 0, image->width - 1);
            const int y = std::clamp(number(cmd, 'y'), 0, image->height - 1);
            const int w = std::clamp(number(cmd, 'w', image->width - x), 1, image->width - x);
            const int h = std::clamp(number(cmd, 'h', image->height - y), 1, image->height - y);
            const int cols = std::clamp(number(cmd, 'c'), 0, 512);
            const int rows = std::clamp(number(cmd, 'r'), 0, 128);
            const int dx = std::clamp(number(cmd, 'X'), 0, cellWidth - 1);
            const int dy = std::clamp(number(cmd, 'Y'), 0, cellHeight - 1);
            if (placementId) std::erase_if(visible, [&](const auto &item) {
                return item.image->id == image->id && item.id == placementId;
            });
            if (visible.size() >= placementLimit) visible.erase(visible.begin());
            visible.push_back({image, placementId, row, column, alternate,
                x, y, w, h, dx, dy, cols, rows, number(cmd, 'z')});
            if (number(cmd, 'C') == 0) {
                const int measuredWidth = rows ? std::max(1, (rows * cellHeight - dy) * w / h) : w;
                const int measuredHeight = cols ? std::max(1, (cols * cellWidth - dx) * h / w) : h;
                cursorDisplacement = {rows > 0 ? rows : (measuredHeight + dy + cellHeight - 1) / cellHeight,
                    cols > 0 ? cols : (measuredWidth + dx + cellWidth - 1) / cellWidth};
            }
        }
        if (identifier(cmd, 'i') || imageNumber) respond(cmd, imageId, imageNumber, status, reply);
    }
    transferHeader.clear();
    transferData.clear();
    return cursorDisplacement;
}

ImageRect imageRect(const Placement &item, float cellWidth, float lineHeight) {
    float x = item.column * cellWidth + item.cellX;
    float y = item.row * lineHeight + item.cellY;
    float w = item.columns ? item.columns * cellWidth - item.cellX : item.width;
    float h = item.rows ? item.rows * lineHeight - item.cellY : item.height;
    if (!item.columns && item.rows) w = h * item.width / item.height;
    if (!item.rows && item.columns) h = w * item.height / item.width;
    if (item.columns && item.rows) {
        const float scale = std::min(w / item.width, h / item.height);
        x += (w - scale * item.width) / 2;
        y += (h - scale * item.height) / 2;
        w = scale * item.width;
        h = scale * item.height;
    }
    return {x, y, w, h};
}

int imageLayer(const Placement &item) {
    return item.z >= 0 ? 1 : item.z < -1073741824 ? -1 : 0;
}

void Graphics::clearScreen(bool alternate) {
    std::erase_if(visible, [=](const auto &item) { return item.alternate == alternate; });
}

void Graphics::prune(int oldestRow) {
    std::erase_if(visible, [=](const auto &item) {
        return !item.alternate && item.row < oldestRow - 128;
    });
}
}
