#include "trace.hpp"
#include <array>
#include <fstream>
#include <iomanip>
#include <sstream>

namespace trace {
namespace {
constexpr std::array<char, 8> magic{'C', 'A', 'E', 'W', 'G', 'C', '1', '\0'};

template<class T> void put(std::ostream& stream, const T& value) {
    stream.write(reinterpret_cast<const char*>(&value), sizeof(T));
}

template<class T> T get(std::istream& stream) {
    T value{};
    stream.read(reinterpret_cast<char*>(&value), sizeof(T));
    return value;
}

std::ofstream create(const fs::path& path) {
    std::ofstream out;
    out.exceptions(std::ios::failbit | std::ios::badbit);
    out.open(path, std::ios::binary);
    return out;
}
} // namespace

void Geometry::validate() const {
    // Limit capture to the fixed post-resize demo scene.
    if (!((width == 1280 && height == 720) || (width == 960 && height == 540)) || first < 96 || first > 112)
        throw std::runtime_error("Expected post-resize dimensions 1280x720 or 960x540 and a start ID in [96,112]");
}

void save(const fs::path& dir, const Recording& data) {
    auto out = create(dir / "pixels.bin");
    put(out, magic);
    put(out, data.geometry.width);
    put(out, data.geometry.height);
    put(out, data.geometry.first);
    put(out, static_cast<int>(data.presents.size()));
    put(out, static_cast<int>(data.samples.size()));
    for (auto p : data.presents) {
        put(out, p.id);
        put(out, p.received);
    }
    for (const auto& s : data.samples) {
        put(out, s.timestamp);
        out.write(reinterpret_cast<const char*>(s.pixels.data()), s.pixels.size() * sizeof(Bgra));
    }
    out.close();
}

Recording load(const fs::path& dir) {
    std::ifstream in;
    in.exceptions(std::ios::badbit | std::ios::failbit);
    in.open(dir / "pixels.bin", std::ios::binary);
    if (get<std::array<char, 8>>(in) != magic) throw std::runtime_error("Unrecognized trace header");
    Recording data{};
    data.geometry = {get<int>(in), get<int>(in), get<int>(in)};
    data.geometry.validate();
    const int presents = get<int>(in), samples = get<int>(in);
    if (presents < 0 || presents > 96 || samples < 0 || samples > 1024)
        throw std::runtime_error("Invalid trace lengths");
    for (int i = 0; i < presents; ++i)
        data.presents.push_back({get<int>(in), get<Time>(in)});
    for (int i = 0; i < samples; ++i) {
        auto& s = data.samples.emplace_back();
        s.timestamp = get<Time>(in);
        s.pixels.resize(data.geometry.count());
        in.read(reinterpret_cast<char*>(s.pixels.data()), s.pixels.size() * sizeof(Bgra));
    }
    if (in.peek() != std::char_traits<char>::eof()) throw std::runtime_error("Unexpected trace suffix");
    return data;
}

std::string Verdict::json(bool enabled) const {
    std::ostringstream out;
    out << "{\"source\":\"Windows.Graphics.Capture\",\"clock\":\"SystemRelativeTime-100ns\","
        << "\"mode\":\"" << (enabled ? "on" : "off") << "\",\"pass\":" << (reason.empty() ? "true" : "false")
        << ",\"reason\":\"" << reason << "\",\"appSubmissions\":" << appSubmissions
        << ",\"captured\":" << captured << ",\"observedApps\":" << observedApps
        << ",\"intermediatePositions\":" << intermediatePositions << ",\"bracketedIntervals\":" << bracketedIntervals
        << ",\"invalidGeometry\":" << invalidGeometry << ",\"invalidUi\":" << invalidUi
        << ",\"reversals\":" << reversals << ",\"completeIntervals\":{";
    for (int n = 2; n <= 6; ++n) {
        if (n > 2) out << ',';
        out << '"' << n << "x\":" << completeIntervals[n];
    }
    out << "}}";
    return out.str();
}

void report(const fs::path& dir, const Recording& data, bool enabled, const Verdict& result) {
    auto summary = create(dir / "result.json");
    summary << result.json(enabled) << '\n';
    auto app = create(dir / "presents.csv");
    app << "id,notificationReceived100ns\n";
    for (auto p : data.presents) app << p.id << ',' << p.received << '\n';
    auto samples = create(dir / "samples.csv");
    samples << "index,systemRelativeTime100ns,centerX,faceWidth,projectedId,uiAgreement,uiMeanDelta,fiducials,geometry,class\n";
    samples << std::setprecision(9);
    for (std::size_t i = 0; i < result.measurements.size(); ++i) {
        const auto& m = result.measurements[i];
        samples << i << ',' << data.samples[i].timestamp << ',' << m.center << ',' << m.width << ',' << m.projectedId
                << ',' << m.uiAgreement << ',' << m.uiDelta << ',' << m.fiducials << ',' << m.geometry
                << ',' << result.labels.at(i) << '\n';
    }
}

// 24-bit BMP with top-down scan lines. Both post-resize widths are multiples of four.
void screenshot(const fs::path& dir, int index, Geometry g, const std::vector<Bgra>& image) {
    auto out = create(dir / ("sample-" + std::to_string(index) + ".bmp"));
    const int bytes = g.width * g.height * 3;
    out.write("BM", 2);
    put(out, 54 + bytes);
    put(out, 0);
    put(out, 54);
    put(out, 40);
    put(out, g.width);
    put(out, -g.height);
    put<std::uint16_t>(out, 1);
    put<std::uint16_t>(out, 24);
    put(out, 0);
    put(out, bytes);
    for (int i = 0; i < 4; ++i) put(out, 0);
    std::vector<std::uint8_t> line(g.width * 3);
    for (int y = 0; y < g.height; ++y) {
        for (int x = 0; x < g.width; ++x) {
            auto p = image[y * g.width + x];
            line[x * 3] = p.b;
            line[x * 3 + 1] = p.g;
            line[x * 3 + 2] = p.r;
        }
        out.write(reinterpret_cast<const char*>(line.data()), line.size());
    }
}
} // namespace trace
