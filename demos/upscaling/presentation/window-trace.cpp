#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <tlhelp32.h>
#include <dwmapi.h>
#include <d3d11.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Graphics.Capture.h>
#include <winrt/Windows.Graphics.DirectX.Direct3D11.h>
#include <windows.graphics.capture.interop.h>
#include <windows.graphics.directx.direct3d11.interop.h>
#include <algorithm>
#include <charconv>
#include <cmath>
#include <iostream>
#include <limits>
#include <map>
#include "trace.hpp"

namespace {
using namespace trace;
using namespace winrt::Windows::Graphics::Capture;
using winrt::check_hresult;
using winrt::check_bool;

Time clock100ns() {
    static const Time frequency = [] {
        LARGE_INTEGER value{};
        check_bool(QueryPerformanceFrequency(&value));
        return value.QuadPart;
    }();
    LARGE_INTEGER value{};
    check_bool(QueryPerformanceCounter(&value));
    return value.QuadPart / frequency * 10000000 + (value.QuadPart % frequency) * 10000000 / frequency;
}

std::uint64_t decimal(std::wstring_view text) {
    std::uint64_t result = 0;
    if (text.empty()) throw std::runtime_error("Missing decimal argument");
    for (const auto c : text) {
        if (c < L'0' || c > L'9' || result > (UINT64_MAX - (c - L'0')) / 10)
            throw std::runtime_error("Invalid decimal argument");
        result = result * 10 + c - L'0';
    }
    return result;
}

int dimension(std::wstring_view text) {
    auto n = decimal(text);
    if (n > INT_MAX) throw std::runtime_error("Dimension exceeds signed integer range");
    return static_cast<int>(n);
}

bool option(std::wstring_view mode) {
    if (mode == L"on") return true;
    if (mode == L"off") return false;
    throw std::runtime_error("Expected on or off");
}

DWORD parentPid() {
    winrt::handle snapshot{CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)};
    if (snapshot.get() == INVALID_HANDLE_VALUE) winrt::throw_last_error();
    PROCESSENTRY32W entry{};
    entry.dwSize = sizeof(entry);
    check_bool(Process32FirstW(snapshot.get(), &entry));
    do {
        if (entry.th32ProcessID == GetCurrentProcessId() && entry.th32ParentProcessID)
            return entry.th32ParentProcessID;
    } while (Process32NextW(snapshot.get(), &entry));
    throw std::runtime_error("Cannot determine the process that launched this trace");
}

FILETIME started(HANDLE process) {
    FILETIME creation{}, exit{}, kernel{}, user{};
    check_bool(GetProcessTimes(process, &creation, &exit, &kernel, &user));
    return creation;
}

// The only capture target is the explicitly supplied top-level window of our live parent.
// Reject a reused parent PID before a capture item can be created.
class Target {
    DWORD pid = parentPid();
    winrt::handle parent{OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid)};
public:
    const HWND hwnd;
    explicit Target(HWND handle) : hwnd(handle) {
        if (!parent) winrt::throw_last_error();
        auto p = started(parent.get()), child = started(GetCurrentProcess());
        if (CompareFileTime(&p, &child) > 0) throw std::runtime_error("Parent process identity changed");
        check();
    }

    void check() const {
        DWORD actual = 0;
        if (WaitForSingleObject(parent.get(), 0) != WAIT_TIMEOUT || !hwnd ||
            !GetWindowThreadProcessId(hwnd, &actual) || actual != pid || GetAncestor(hwnd, GA_ROOT) != hwnd ||
            !IsWindowVisible(hwnd) || IsIconic(hwnd))
            throw std::runtime_error("Expected a visible top-level demo HWND belonging to the live parent process");
    }

    POINT clientOrigin(Geometry g, int width, int height) const {
        RECT client{};
        check_bool(GetClientRect(hwnd, &client));
        if (client.right != g.width || client.bottom != g.height)
            throw std::runtime_error("Client dimensions changed or DPI scaling differs from the requested pixel size");
        if (width == g.width && height == g.height) return {};
        POINT origin{};
        check_bool(ClientToScreen(hwnd, &origin));
        RECT window{}, visible{};
        check_bool(GetWindowRect(hwnd, &window));
        check_hresult(DwmGetWindowAttribute(hwnd, DWMWA_EXTENDED_FRAME_BOUNDS, &visible, sizeof(visible)));
        for (const RECT bounds : {visible, window}) {
            if (bounds.right - bounds.left != width || bounds.bottom - bounds.top != height) continue;
            POINT p{origin.x - bounds.left, origin.y - bounds.top};
            if (p.x >= 0 && p.y >= 0 && p.x + g.width <= width && p.y + g.height <= height) return p;
        }
        throw std::runtime_error("Capture dimensions do not identify the demo's client area");
    }
};

class Source {
    winrt::com_ptr<ID3D11Device> device;
    winrt::com_ptr<ID3D11DeviceContext> context;
    winrt::com_ptr<ID3D11Texture2D> staging;
    Direct3D11CaptureFramePool pool{nullptr};
    GraphicsCaptureSession session{nullptr};
    winrt::Windows::Graphics::SizeInt32 size{};
    POINT origin{};
public:
    Source(const Target& target, Geometry g) {
        using namespace winrt::Windows::Graphics::DirectX;
        if (!GraphicsCaptureSession::IsSupported()) throw std::runtime_error("Windows Graphics Capture unavailable");
        check_hresult(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                                       nullptr, 0, D3D11_SDK_VERSION, device.put(), nullptr, context.put()));
        winrt::com_ptr<IInspectable> inspectable;
        check_hresult(CreateDirect3D11DeviceFromDXGIDevice(device.as<IDXGIDevice>().get(), inspectable.put()));
        auto winrtDevice = inspectable.as<Direct3D11::IDirect3DDevice>();
        auto interop = winrt::get_activation_factory<GraphicsCaptureItem, IGraphicsCaptureItemInterop>();
        GraphicsCaptureItem item{nullptr};
        target.check();
        check_hresult(interop->CreateForWindow(target.hwnd, winrt::guid_of<GraphicsCaptureItem>(), winrt::put_abi(item)));
        target.check();
        size = item.Size();
        origin = target.clientOrigin(g, size.Width, size.Height);
        std::cerr << "WGC target " << size.Width << "x" << size.Height << ", client " << g.width << "x" << g.height
                  << " at (" << origin.x << ", " << origin.y << ")\n";
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = g.width;
        desc.Height = g.height;
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_STAGING;
        desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        check_hresult(device->CreateTexture2D(&desc, nullptr, staging.put()));
        pool = Direct3D11CaptureFramePool::CreateFreeThreaded(winrtDevice, DirectXPixelFormat::B8G8R8A8UIntNormalized, 4, size);
        session = pool.CreateCaptureSession(item);
        session.IsCursorCaptureEnabled(false);
        if (session.IsCursorCaptureEnabled()) throw std::runtime_error("Cursor capture could not be disabled");
        target.check();
        session.StartCapture();
    }

    template<class Consumer>
    bool next(const Target& target, Geometry g, Consumer consume) {
        auto frame = pool.TryGetNextFrame();
        if (!frame) return false;
        target.check();
        const auto timestamp = frame.SystemRelativeTime().count();
        const auto content = frame.ContentSize();
        if (content.Width != size.Width || content.Height != size.Height)
            throw std::runtime_error("Window changed size during the trace");
        auto access = frame.Surface().as<::Windows::Graphics::DirectX::Direct3D11::IDirect3DDxgiInterfaceAccess>();
        winrt::com_ptr<ID3D11Texture2D> source;
        check_hresult(access->GetInterface(__uuidof(ID3D11Texture2D), source.put_void()));
        D3D11_TEXTURE2D_DESC desc{};
        source->GetDesc(&desc);
        const UINT x = origin.x, y = origin.y;
        const D3D11_BOX box{x, y, 0, x + g.width, y + g.height, 1};
        if (desc.Format != DXGI_FORMAT_B8G8R8A8_UNORM || desc.Width < box.right || desc.Height < box.bottom)
            throw std::runtime_error("Incompatible WGC texture");
        context->CopySubresourceRegion(staging.get(), 0, 0, 0, 0, source.get(), 0, &box);
        D3D11_MAPPED_SUBRESOURCE mapped{};
        check_hresult(context->Map(staging.get(), 0, D3D11_MAP_READ, 0, &mapped));
        try {
            consume(timestamp, static_cast<const Bgra*>(mapped.pData), static_cast<int>(mapped.RowPitch / sizeof(Bgra)));
        } catch (...) {
            context->Unmap(staging.get(), 0);
            throw;
        }
        context->Unmap(staging.get(), 0);
        frame.Close();
        return true;
    }

    void close() {
        session.Close();
        pool.Close();
    }
};

void readCommands(Recording& data, std::string& partial, Time& stop) {
    const auto pipe = GetStdHandle(STD_INPUT_HANDLE);
    DWORD available{};
    check_bool(PeekNamedPipe(pipe, nullptr, 0, nullptr, &available, nullptr));
    if (!available) return;
    char bytes[256];
    DWORD count{};
    check_bool(ReadFile(pipe, bytes, std::min<DWORD>(available, sizeof(bytes)), &count, nullptr));
    partial.append(bytes, count);
    for (auto end = partial.find('\n'); end != std::string::npos; end = partial.find('\n')) {
        auto line = partial.substr(0, end);
        partial.erase(0, end + 1);
        if (line.ends_with('\r')) line.pop_back();
        if (line == "END") {
            if (!partial.empty()) throw std::runtime_error("Unexpected data after END");
            stop = clock100ns() + 3000000;
            return;
        }
        int id = -1;
        auto result = std::from_chars(line.data(), line.data() + line.size(), id);
        if (result.ec != std::errc() || result.ptr != line.data() + line.size() ||
            id != data.geometry.first + static_cast<int>(data.presents.size()) || id > 191)
            throw std::runtime_error("Missing, malformed, duplicate or out-of-order Present ID");
        data.presents.push_back({id, clock100ns()});
    }
    if (partial.size() > 12) throw std::runtime_error("Malformed Present command");
}

int capture(HWND hwnd, const fs::path& dir, Geometry g, bool enabled, int multiplier) {
    g.validate();
    Target target(hwnd);
    if (GetFileType(GetStdHandle(STD_INPUT_HANDLE)) != FILE_TYPE_PIPE)
        throw std::runtime_error("The launching demo must supply a command pipe");
    fs::create_directories(dir);
    if (!fs::is_empty(dir)) throw std::runtime_error("A fresh trace directory is required");
    Source source(target, g);
    Recording data{g, {}, {}};
    std::map<int, std::vector<Bgra>> snapshots;
    double previous = -1;
    std::string partial;
    Time stop = 0, deadline = clock100ns() + 600000000;
    std::cout << "READY" << std::endl;
    while (!stop || clock100ns() < stop) {
        if (clock100ns() > deadline) throw std::runtime_error("Timed out waiting for the demo");
        target.check();
        if (!stop) readCommands(data, partial, stop);
        const bool gotFrame = source.next(target, g, [&](Time time, const Bgra* image, int stride) {
            if (data.samples.size() >= 1024) throw std::runtime_error("Too many WGC samples");
            auto sample = extract(g, time, image, stride);
            const auto m = measure(g, sample, sample);
            // Save a short sequence of distinct full client frames, plus exact test pixels for every sample.
            if (snapshots.size() < 12 && m.geometry && m.projectedId >= g.first + 1 && m.projectedId <= 144.2 &&
                std::abs(m.projectedId - previous) > 0.16) {
                auto& copy = snapshots[static_cast<int>(data.samples.size())];
                copy.reserve(g.width * g.height);
                for (int y = 0; y < g.height; ++y)
                    copy.insert(copy.end(), image + y * stride, image + y * stride + g.width);
                previous = m.projectedId;
            }
            data.samples.push_back(std::move(sample));
        });
        if (!gotFrame) Sleep(1);
    }
    source.close();
    save(dir, data);
    for (const auto& [index, image] : snapshots) screenshot(dir, index, g, image);
    const auto checked = load(dir);
    const auto verdict = verify(checked, enabled, multiplier);
    report(dir, checked, enabled, verdict);
    std::cout << verdict.json(enabled) << std::endl;
    return verdict.reason.empty() ? 0 : 3;
}
} // namespace

int wmain(int argc, wchar_t** argv) {
    try {
        if (argc == 2 && std::wstring_view(argv[1]) == L"--self-test") {
            trace::selfTest();
            return 0;
        }
        if ((argc == 4 || argc == 5) && std::wstring_view(argv[1]) == L"--verify") {
            const bool enabled = option(argv[3]);
            const auto result = trace::verify(trace::load(argv[2]), enabled, argc == 5 ? dimension(argv[4]) : 0);
            std::cout << result.json(enabled) << std::endl;
            return result.reason.empty() ? 0 : 3;
        }
        if (argc != 7 && argc != 8)
            throw std::runtime_error("window-trace <hwnd> <output> <firstFrame> <width> <height> <off|on> [multiplier]");
        check_bool(SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2));
        winrt::init_apartment(winrt::apartment_type::multi_threaded);
        return capture(reinterpret_cast<HWND>(decimal(argv[1])), argv[2],
                       {dimension(argv[4]), dimension(argv[5]), dimension(argv[3])}, option(argv[6]), argc == 8 ? dimension(argv[7]) : 0);
    } catch (const winrt::hresult_error& failure) {
        std::cerr << "Windows capture error 0x" << std::hex << static_cast<unsigned>(failure.code())
                  << ": " << winrt::to_string(failure.message()) << '\n';
    } catch (const std::exception& failure) {
        std::cerr << "Trace error: " << failure.what() << '\n';
    }
    return 2;
}
