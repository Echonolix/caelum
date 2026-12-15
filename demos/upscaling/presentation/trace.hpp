#pragma once

#include <array>
#include <cstdint>
#include <filesystem>
#include <stdexcept>
#include <string>
#include <vector>

namespace trace {
namespace fs = std::filesystem;
using Time = std::int64_t; // SystemRelativeTime and QPC, both in 100 ns units.
struct Bgra {
    std::uint8_t b, g, r, a;
};
static_assert(sizeof(Bgra) == 4);

struct Geometry {
    int width, height, first;
    static constexpr int rows = 9;
    int row(int i) const { return height * (42 + 2 * i) / 100; }
    int left() const { return width * 75 / 1000; }
    int top() const { return height * 75 / 1000; }
    int right() const { return width * 285 / 1000; }
    int bottom() const { return height * 150 / 1000; }
    int count() const { return rows * width + (right() - left()) * (bottom() - top()) + 5; }
    void validate() const;
};

struct Present {
    int id;
    Time received;
};
struct Sample {
    Time timestamp;
    std::vector<Bgra> pixels;
};
struct Recording {
    Geometry geometry;
    std::vector<Present> presents;
    std::vector<Sample> samples;
};

struct Measurement {
    double center, width, projectedId, uiAgreement, uiDelta;
    bool fiducials, geometry;
};
struct Verdict {
    int appSubmissions = 0, observedApps = 0, intermediatePositions = 0, bracketedIntervals = 0;
    int captured = 0, invalidGeometry = 0, invalidUi = 0, reversals = 0;
    std::array<int, 7> completeIntervals{}; // indexed by measured multiplier, 2..6
    std::string reason;
    std::vector<Measurement> measurements;
    std::vector<std::string> labels;
    std::string json(bool enabled) const;
};

Sample extract(Geometry g, Time timestamp, const Bgra* pixels, int stride);
Measurement measure(Geometry g, const Sample& sample, const Sample& reference);
Verdict verify(const Recording& recording, bool enabled, int expectedMultiplier = 0);
void save(const fs::path& dir, const Recording& recording);
Recording load(const fs::path& dir);
void report(const fs::path& dir, const Recording& recording, bool enabled, const Verdict& result);
void screenshot(const fs::path& dir, int index, Geometry g, const std::vector<Bgra>& image);
void selfTest();
} // namespace trace
