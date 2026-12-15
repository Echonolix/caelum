#pragma once
// Common transport for the three separately compiled ABI oracles.
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <type_traits>

static_assert(sizeof(void*) == 8 && sizeof(bool) == 1);
template<class T> constexpr const char* fieldType();
void symbols();
void constants();
bool layouts(FILE* file, bool verify);

template<class T>
constexpr char carrier() {
    if constexpr (std::is_pointer_v<T>) return 'p';
    if constexpr (std::is_reference_v<T>) return 'p';
    if constexpr (std::is_same_v<T, uint8_t>) return 'c';
    if constexpr (std::is_same_v<T, uint64_t>) return 'q';
    if constexpr (std::is_same_v<T, bool>) return 'b';
    if constexpr (std::is_same_v<T, float>) return 'f';
    if constexpr (std::is_same_v<T, uint32_t>) return 'u';
    if constexpr (std::is_enum_v<T> && sizeof(T) == 4) return 'i';
    return '?';
}

template<class... Args>
void signature(const char* name, ProbeResult (*)(Args...)) {
    static_assert(((carrier<Args>() != '?') && ...));
    std::printf("S %s i", name);
    (std::putchar(carrier<Args>()), ...);
    std::putchar('\n');
}

#define SYMBOL(name, ...) \
    static_assert(std::is_same_v<decltype(&name), ProbeResult (*)(__VA_ARGS__)>); \
    signature(#name, static_cast<decltype(&name)>(nullptr))
#define ENUM(T) static_assert(sizeof(T) == 4 && std::is_signed_v<std::underlying_type_t<T>>)
#define VALUE(name) std::printf("E %s %d\n", #name, static_cast<int>(name))

// Each run writes or checks element 1 of a zeroed pair. Pointer fields contain only
// test bits and are never dereferenced or passed into XeSS or a graphics API.
template<class T>
void sample(T& field, unsigned index, bool reverse) {
    if constexpr (std::is_enum_v<T>) {
        field = enumSample(static_cast<T>(0), reverse);
    } else if constexpr (std::is_same_v<T, float>) {
        field = (reverse ? 29.75f : -13.25f) + index;
    } else {
        auto* bytes = reinterpret_cast<unsigned char*>(&field);
        for (size_t i = 0; i < sizeof(T); ++i) {
            bytes[i] = static_cast<unsigned char>(128 + ((index * 11 + i * 17 + (reverse ? 61 : 0)) % 127));
        }
    }
}

template<class T>
void hex(const T& value) {
    auto* bytes = reinterpret_cast<const unsigned char*>(&value);
    for (size_t i = 0; i < sizeof(T); ++i) std::printf("%02x", bytes[i]);
}

template<class T>
void field(const char* name, size_t offset, T& source, T& expected, unsigned index) {
    static_assert(fieldType<T>() != nullptr);
    sample(source, index, false);
    sample(expected, index, true);
    std::printf("F %s %zu %zu %s ", name, offset, sizeof(T), fieldType<T>());
    hex(source);
    std::putchar(' ');
    hex(expected);
    std::putchar('\n');
}

template<class T, class Fill>
bool record(FILE* file, bool verify, const char* name, Fill fill) {
    T source[2], expected[2];
    std::memset(source, 0, sizeof(source));
    std::memset(expected, 0, sizeof(expected));
    std::printf("R %s %zu %zu\n", name, sizeof(T), alignof(T));
    fill(source[1], expected[1]);
    if (!verify) return std::fwrite(source, sizeof(source), 1, file) == 1;
    if (std::fread(source, sizeof(source), 1, file) != 1 || std::memcmp(source, expected, sizeof(source)) != 0) {
        std::fprintf(stderr, "Kotlin to C++ mismatch in %s\n", name);
        return false;
    }
    return true;
}

#define RECORD(TY, ...) if (!record<TY>(file, verify, #TY, [](TY& a, TY& b) { \
    using T = TY; unsigned index = 0; __VA_ARGS__ })) return false
#define F(member) field(#member, offsetof(T, member), a.member, b.member, index++)

int wmain(int argc, wchar_t** argv) {
    if (argc != 3) return 1;
    if (std::wcscmp(argv[1], L"version") == 0) {
        const auto library = LoadLibraryW(argv[2]);
        if (!library) return 2;
        auto getVersion = reinterpret_cast<VersionFunction>(GetProcAddress(library, versionSymbol));
        Version version{};
        const int status = getVersion ? static_cast<int>(getVersion(&version)) : -1;
        FreeLibrary(library);
        if (status != 0) return 3;
        std::printf("%u.%u.%u.%u\n", version.major, version.minor, version.patch, version.reserved);
        return 0;
    }
    const bool verify = std::wcscmp(argv[1], L"verify") == 0;
    FILE* file = nullptr;
    if (_wfopen_s(&file, argv[2], verify ? L"rb" : L"wb") != 0) return 4;
    const bool match = layouts(file, verify);
    if (std::fclose(file) != 0 || !match) return 5;
    constants();
    symbols();
    return 0;
}
