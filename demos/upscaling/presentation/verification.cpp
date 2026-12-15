#include "trace.hpp"
#include <algorithm>
#include <array>
#include <cmath>
#include <set>

namespace trace {
Sample extract(Geometry g, Time timestamp, const Bgra* pixels, int stride) {
    Sample s{timestamp, {}};
    auto& p = s.pixels;
    p.reserve(g.count());
    for (int i = 0; i < g.rows; ++i) {
        auto begin = pixels + stride * g.row(i);
        p.insert(p.end(), begin, begin + g.width);
    }
    for (int y = g.top(); y < g.bottom(); ++y) {
        auto begin = pixels + stride * y;
        p.insert(p.end(), begin + g.left(), begin + g.right());
    }
    for (int y : {g.height / 32, g.height - g.height / 32})
        for (int x : {g.width / 40, g.width - g.width / 40})
            p.push_back(pixels[y * stride + x]);
    p.push_back(pixels[(g.height / 10) * stride + g.width / 2]);
    return s;
}

namespace {
// The side faces are dark red too. Locate the bright front face alone, excluding
// the receding side that grows as the block moves away from the image center.
std::pair<double, double> front(const Bgra* line, int width) {
    int start = 0, end = -1, bestLeft = 0, bestRight = -1;
    for (int x = 0; x < width; ++x) {
        auto p = line[x];
        if (p.r < 170 || p.r < p.g + 45 || p.r < p.b + 64) continue;
        if (x - end > 3) start = x;
        end = x;
        if (end - start > bestRight - bestLeft) {
            bestLeft = start;
            bestRight = end;
        }
    }
    return {0.5 * (bestLeft + bestRight + 1), bestRight - bestLeft + 1.0};
}

int difference(Bgra a, Bgra b) {
    return std::abs(a.r - b.r) + std::abs(a.g - b.g) + std::abs(a.b - b.b);
}

// Independently sample the interiors of 13 known tick marks and the quiet gaps.
// These are absolute expected locations in the client area, independent of scene motion.
int panelClass(double x, double y) {
    if (x < 0 || x >= 1 || y < 0 || y >= 1) return -1;
    if (x < 0.034) return 1;
    if (x < 0.105 || x >= 0.96) return 0;
    const double tick = (x - 0.105) * 15;
    const int index = static_cast<int>(tick);
    if (tick - index >= 0.48 || std::abs(y - 0.5) >= (index % 4 == 0 ? 0.30 : 0.16)) return 0;
    return index < 8 ? 2 : 3;
}

bool fiducials(const Bgra* colors) {
    auto bright = [](Bgra p) { return (p.r > 125 ? 4 : 0) | (p.g > 125 ? 2 : 0) | (p.b > 125 ? 1 : 0); };
    return bright(colors[0]) == 4 && bright(colors[1]) == 2 && bright(colors[2]) == 1 &&
           bright(colors[3]) == 6 && bright(colors[4]) == 5;
}
} // namespace

Measurement measure(Geometry g, const Sample& sample, const Sample& reference) {
    const auto* p = sample.pixels.data();
    std::array<double, Geometry::rows> centers{}, widths{};
    for (int y = 0; y < g.rows; ++y) {
        auto row = front(p + y * g.width, g.width);
        centers[y] = row.first;
        widths[y] = row.second;
    }
    std::sort(centers.begin(), centers.end());
    std::sort(widths.begin(), widths.end());
    double cx = centers[4], width = widths[4];
    const double expectedWidth = g.height * std::sqrt(3.0) * 0.44 / 3.2;
    const double step = g.width / 96.0;
    const bool valid = std::abs(width - expectedWidth) <= 0.38 * step && centers[7] - centers[1] <= 0.28 * step;
    const double id = 96 + (cx - g.width * 0.25) / step;
    int n = 0, agree = 0, bright = 0, delta = 0, i = g.rows * g.width;
    const Bgra targets[] = {{}, {201, 240, 31, 255}, {214, 230, 56, 255}, {255, 232, 204, 255}};
    for (int y = g.top(); y < g.bottom(); ++y) {
        for (int x = g.left(); x < g.right(); ++x, ++i) {
            const double u = ((x + 0.5) / g.width - 0.08) * 5;
            const double v = ((y + 0.5) / g.height - 0.08) * 16;
            const int kind = panelClass(u, v);
            if (kind < 0 || panelClass(u - 5.0 / g.width, v) != kind || panelClass(u + 5.0 / g.width, v) != kind ||
                panelClass(u, v - 16.0 / g.height) != kind || panelClass(u, v + 16.0 / g.height) != kind) continue;
            ++n;
            if (kind == 0) {
                if (std::max({p[i].r, p[i].g, p[i].b}) < 85) ++agree;
            } else {
                ++bright;
                if (difference(p[i], targets[kind]) <= 54) ++agree;
                delta += difference(p[i], reference.pixels[i]);
            }
        }
    }
    return {cx, width, id, static_cast<double>(agree) / n, delta / (3.0 * bright), fiducials(p + i), valid};
}

Verdict verify(const Recording& data, bool enabled, int expectedMultiplier) {
    if (expectedMultiplier != 0 && (!enabled || expectedMultiplier < 2 || expectedMultiplier > 6))
        throw std::invalid_argument("Expected a fixed multiplier from 2 through 6 for an enabled trace");
    Verdict result;
    const auto g = data.geometry;
    g.validate();
    auto fail = [&](const std::string& why) {
        if (result.reason.empty()) result.reason = why;
    };
    if (data.presents.empty()) {
        fail("no application submissions");
        return result;
    }
    for (std::size_t i = 0; i < data.presents.size(); ++i) {
        const auto& p = data.presents[i];
        if (p.id != g.first + static_cast<int>(i) || p.received <= 0 ||
            (i && p.received <= data.presents[i - 1].received)) {
            fail("invalid submission order");
            return result;
        }
    }
    if (data.presents.back().id < 145) {
        fail("trace ended before the motion turnaround");
        return result;
    }
    // Use only the increasing part of the trajectory. The same position after
    // the turn must never supply a missing second observation for an earlier interval.
    const Time start = data.presents.front().received;
    const Time finish = data.presents[145 - g.first].received;
    result.appSubmissions = 145 - g.first;
    result.labels.resize(data.samples.size(), "outside");
    const Sample* reference = nullptr;
    int lastAnchor = -1;
    double previous = -1;
    std::set<int> anchors, brackets;
    std::vector<int> pending;
    for (int i = 0; i < static_cast<int>(data.samples.size()); ++i) {
        const auto& s = data.samples[i];
        if (s.timestamp <= 0 || (i && s.timestamp <= data.samples[i - 1].timestamp)) fail("non-monotonic WGC times");
        auto m = measure(g, s, reference ? *reference : s);
        result.measurements.push_back(m);
        if (s.timestamp < start || s.timestamp >= finish) continue;
        if (m.geometry && m.projectedId < g.first - 0.15 && lastAnchor < 0) continue;
        ++result.captured;
        if (!m.fiducials || m.uiAgreement < 0.97 || m.uiDelta > 6.0) {
            ++result.invalidUi;
            result.labels[i] = "invalidUi";
            continue;
        }
        if (!reference) reference = &s;
        if (!m.geometry || m.projectedId < g.first - 0.15 || m.projectedId > 144.15) {
            ++result.invalidGeometry;
            result.labels[i] = "invalidGeometry";
            continue;
        }
        if (m.projectedId < previous - 0.18) ++result.reversals;
        previous = m.projectedId;
        const int nearest = static_cast<int>(std::round(m.projectedId));
        const double phase = std::abs(m.projectedId - nearest);
        const auto submitted = data.presents[nearest - g.first].received;
        // Receipt is sampled on the child. Permit one late 60 Hz wakeup and
        // bounded compositor buffering, but reject a stale or unrelated replay.
        if (s.timestamp < submitted - 700000 || s.timestamp > submitted + 3000000)
            fail("position outside the submitted timeline");
        if (phase <= 0.15) {
            const bool distinct = anchors.insert(nearest).second;
            result.labels[i] = distinct ? "application" : "repeat";
            if (!pending.empty() && nearest == lastAnchor + 1 && distinct) {
                brackets.insert(lastAnchor);
                result.intermediatePositions += static_cast<int>(pending.size());
                for (auto j : pending) result.labels[j] = "intermediate";
            }
            pending.clear();
            lastAnchor = nearest;
        } else if (phase >= 0.22 && std::floor(m.projectedId) == lastAnchor) {
            if (pending.empty() || m.projectedId - result.measurements[pending.back()].projectedId > 0.16) {
                result.labels[i] = "unbracketed";
                pending.push_back(i);
            } else {
                result.labels[i] = "repeat";
            }
        } else {
            result.labels[i] = "ambiguous";
        }
    }
    // Independent of the conservative binary on/off classifier above. Credit a
    // multiplier only for a contiguous run of all of its expected positions,
    // from one application's centre through the next. 0.06 of one motion step
    // is less than half the spacing even at 6x. Repeats never advance a run.
    for (int n = 2; n <= 6; ++n) {
        int previousBin = -1;
        int matched = -1;
        for (std::size_t i = 0; i < result.labels.size(); ++i) {
            const auto& label = result.labels[i];
            if (label == "outside") continue;
            const auto& m = result.measurements[i];
            const int bin = static_cast<int>(std::round(m.projectedId * n));
            if (label == "invalidUi" || label == "invalidGeometry" ||
                std::abs(m.projectedId - static_cast<double>(bin) / n) > 0.06) {
                matched = previousBin = -1;
                continue;
            }
            if (bin == previousBin) continue;
            if (matched >= 0 && bin == previousBin + 1) {
                if (++matched == n) ++result.completeIntervals[n];
            } else {
                matched = -1;
            }
            if (bin % n == 0) matched = 0;
            previousBin = bin;
        }
    }
    result.observedApps = static_cast<int>(anchors.size());
    result.bracketedIntervals = static_cast<int>(brackets.size());
    if (result.invalidUi) fail("missing, shifted or unstable UI or orientation markers");
    if (result.reversals) fail("foreground reversed before the turnaround");
    if (result.invalidGeometry > result.captured / 10) fail("missing or malformed foreground");
    if (result.observedApps * 3 < result.appSubmissions * 2) fail("too few distinct application positions");
    if (enabled) {
        if (expectedMultiplier && result.completeIntervals[expectedMultiplier] < 4)
            fail("fewer than four complete " + std::to_string(expectedMultiplier) + "x intervals");
        if (result.bracketedIntervals < 4) fail("insufficient consecutive application-to-intermediate-to-application observations");
        if (result.observedApps + result.intermediatePositions <= result.appSubmissions)
            fail("observed distinct positions do not exceed the submitted frame count");
    } else if (result.bracketedIntervals) {
        fail("interpolation found in the ordinary presentation control");
    }
    return result;
}
} // namespace trace
