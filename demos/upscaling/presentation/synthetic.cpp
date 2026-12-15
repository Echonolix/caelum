#include "trace.hpp"
#include <algorithm>
#include <cmath>
#include <iostream>

namespace trace {
namespace {
struct Fixture {
    Geometry g;
    std::vector<Bgra> frame;
    explicit Fixture(Geometry dimensions) : g(dimensions), frame(g.width * g.height, {99, 72, 48, 255}) {
        const Bgra markers[] = {{0, 0, 186, 255}, {0, 186, 0, 255}, {186, 0, 0, 255}, {0, 186, 186, 255}};
        int n = 0;
        for (int y : {g.height / 32, g.height - g.height / 32})
            for (int x : {g.width / 40, g.width - g.width / 40}) frame[y * g.width + x] = markers[n++];
        frame[(g.height / 10) * g.width + g.width / 2] = {200, 40, 194, 255};
        // Draw the demo's HUD as separate rectangles in client pixel space.
        auto rect = [&](double x1, double y1, double x2, double y2, Bgra c) {
            const auto x = [&](double u) { return static_cast<int>(std::round(g.width * (0.08 + 0.20 * u))); };
            const auto y = [&](double v) { return static_cast<int>(std::round(g.height * (0.08 + 0.0625 * v))); };
            for (int j = y(y1); j < y(y2); ++j)
                std::fill(frame.begin() + j * g.width + x(x1), frame.begin() + j * g.width + x(x2), c);
        };
        rect(0, 0, 1, 1, {26, 14, 12, 255});
        rect(0, 0, 0.034, 1, {201, 240, 31, 255});
        for (int i = 0; i < 13; ++i) {
            const double left = 0.105 + i / 15.0;
            const double h = (i % 4 == 0) ? 0.30 : 0.16;
            rect(left, 0.5 - h, left + 0.032, 0.5 + h, i < 8 ? Bgra{214, 230, 56, 255} : Bgra{255, 232, 204, 255});
        }
    }

    Sample sample(double frameId, Time time) {
        double center = g.width * (0.5 + (frameId - 120) / 96.0);
        double half = g.height * 0.1190785;
        for (int row = 0; row < g.rows; ++row) {
            auto line = frame.begin() + g.width * g.row(row);
            std::fill(line, line + g.width, Bgra{99, 72, 48, 255});
            std::fill(line + std::lround(center - half), line + std::lround(center + half), Bgra{43, 60, 187, 255});
        }
        return extract(g, time, frame.data(), g.width);
    }

    Recording record(int multiplier) {
        Recording data{g, {}, {}};
        for (int i = g.first; i <= 159; ++i) {
            const auto t = 10000000LL + i * 420000LL;
            data.presents.push_back({i, t});
            if (i > 144) continue;
            for (int part = 0; part < multiplier; ++part) {
                if (i == 144 && part) break;
                data.samples.push_back(sample(i + static_cast<double>(part) / multiplier,
                                              t + 10000 + part * 420000LL / multiplier));
            }
        }
        return data;
    }
};

void expect(const Recording& data, bool enabled, bool pass, const char* name) {
    const auto result = verify(data, enabled);
    if (result.reason.empty() != pass)
        throw std::runtime_error(std::string("Synthetic case failed: ") + name + " " + result.json(enabled));
}
} // namespace

void selfTest() {
    for (auto g : {Geometry{1280, 720, 104}, Geometry{960, 540, 104}}) {
        Fixture scene(g);
        const auto control = scene.record(1);
        const auto generated = scene.record(2);
        expect(control, false, true, "ordinary control");
        expect(control, true, false, "ordinary mislabeled as generated");
        expect(generated, true, true, "2x");
        expect(generated, false, false, "generated mislabeled as ordinary");
        expect(scene.record(3), true, true, "3x");
        expect(scene.record(4), true, true, "4x");
        for (int n = 2; n <= 6; ++n) {
            auto exact = scene.record(n);
            auto result = verify(exact, true, n);
            if (verify(exact, true, n == 6 ? 5 : n + 1).reason.empty())
                throw std::runtime_error("A different multiplier passed the fixed-rate check");
            if (!result.reason.empty() || result.completeIntervals[n] != 40)
                throw std::runtime_error("Missing complete " + std::to_string(n) + "x intervals");
            for (int i = 0; i < 40; ++i) exact.samples[i * n + 1].pixels = exact.samples[i * n].pixels;
            const auto missing = verify(exact, true, n);
            if (missing.completeIntervals[n] || missing.reason.empty())
                throw std::runtime_error("A compositor repeat counted as a missing intermediate");
        }
        auto corrupted = generated;
        for (int i = 1; i < 80; i += 2) corrupted.samples[i].pixels = corrupted.samples[i - 1].pixels;
        expect(corrupted, true, false, "repeat-only interpolation");
        expect(corrupted, false, true, "ordinary compositor repeats");
        corrupted = generated;
        for (int i = 1; i < 80; i += 2) {
            for (int x = 0; x < g.width * g.rows; ++x) {
                auto a = generated.samples[i - 1].pixels[x], b = generated.samples[i + 1].pixels[x];
                auto& p = corrupted.samples[i].pixels[x];
                p.r = (a.r + b.r) / 2;
                p.g = (a.g + b.g) / 2;
                p.b = (a.b + b.b) / 2;
            }
        }
        expect(corrupted, true, false, "crossfade between application images");
        corrupted = generated;
        auto& ui = corrupted.samples[25].pixels;
        std::rotate(ui.begin() + g.rows * g.width, ui.begin() + g.rows * g.width + 3, ui.end() - 5);
        expect(corrupted, true, false, "three-pixel UI shift on an intermediate");
        corrupted = generated;
        corrupted.samples[13].timestamp = corrupted.samples[12].timestamp;
        expect(corrupted, true, false, "duplicate WGC clock");
        corrupted = generated;
        corrupted.presents[8].id--;
        expect(corrupted, true, false, "missing application ID");
        corrupted = generated;
        std::swap(corrupted.samples[16].pixels, corrupted.samples[18].pixels);
        expect(corrupted, true, false, "replayed application position");
        corrupted = generated;
        corrupted.samples[15].pixels.back() = {};
        expect(corrupted, true, false, "wrong scene marker");
        corrupted = generated;
        corrupted.samples.resize(20);
        expect(corrupted, true, false, "insufficient observations");
    }
    std::cout << "Window trace self-test passed at both post-resize extents (including complete 2x..6x sequences and missing intermediates, no capture)\n";
}
} // namespace trace
