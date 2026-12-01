// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <functional>
#include <numeric>

class FrameTelemetry {
public:
    using Clock = std::chrono::steady_clock;
    struct Sample {
        float fps, low, submit_ms;
        int shm, ahb, superseded;
    };

    explicit FrameTelemetry(Clock::time_point now) : start(now) {}

    void record(Clock::time_point now, bool hardware_buffer, double cost) {
        if (previous != Clock::time_point{}) {
            intervals[index] = {previous, std::chrono::duration<float>(now - previous).count()};
            index = (index + 1) % intervals.size();
            count = std::min(count + 1, intervals.size());
        }
        previous = now;
        ++(hardware_buffer ? ahb : shm);
        submit_ms += cost;
    }

    void supersede() { ++superseded; }

    Sample sample(Clock::time_point now) {
        const auto frames = shm + ahb;
        const float seconds = std::chrono::duration<float>(now - start).count();
        Sample result{seconds > 0 ? frames / seconds : 0, frames ? low_fps(now) : 0,
            frames ? static_cast<float>(submit_ms / frames) : 0, shm, ahb, superseded};
        start = now;
        shm = ahb = superseded = 0;
        submit_ms = 0;
        return result;
    }

private:
    float low_fps(Clock::time_point now) {
        const auto cutoff = now - std::chrono::seconds(5);
        size_t valid = 0;
        for (size_t offset = 0; offset < count; ++offset) {
            const auto& frame = intervals[(index + intervals.size() - 1 - offset) % intervals.size()];
            if (frame.start < cutoff) break;
            if (frame.seconds > 0) scratch[valid++] = frame.seconds;
        }
        if (valid < 2) return 0;
        const auto slow = (valid + 99) / 100;
        std::nth_element(scratch.begin(), scratch.begin() + slow, scratch.begin() + valid, std::greater<>());
        return slow / std::accumulate(scratch.begin(), scratch.begin() + slow, 0.0f);
    }

    struct Interval { Clock::time_point start; float seconds; };
    std::array<Interval, 2048> intervals{};
    std::array<float, 2048> scratch;
    Clock::time_point start, previous{};
    size_t index = 0, count = 0;
    int shm = 0, ahb = 0, superseded = 0;
    double submit_ms = 0;
};
