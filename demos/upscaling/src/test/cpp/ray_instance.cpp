#include <windows.h>
#include <d3d12.h>
#include <vulkan/vulkan_core.h>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <fstream>

static_assert(sizeof(void*) == 8);
static_assert(sizeof(VkAccelerationStructureInstanceKHR) == 64);
static_assert(sizeof(D3D12_RAYTRACING_INSTANCE_DESC) == 64);
static_assert(offsetof(VkAccelerationStructureInstanceKHR, accelerationStructureReference) == 56);
static_assert(offsetof(D3D12_RAYTRACING_INSTANCE_DESC, AccelerationStructure) == 56);

// The compiler chooses the native bitfield packing. No manual shifts or byte
// offsets are used to construct either definition of the frame-zero instance.
int main(int argc, char** argv) {
    if (argc != 2) return 1;
    constexpr float transform[3][4] = {
        {0.44f, 0, 0, -0.65f}, {0, 0.44f, 0, 1.35f}, {0, 0, 0.30f, 3.50f},
    };
    constexpr uint64_t address = 0x8877665544332200ull;
    D3D12_RAYTRACING_INSTANCE_DESC dx{};
    std::memcpy(dx.Transform, transform, sizeof(transform));
    dx.InstanceID = 12;
    dx.InstanceMask = 255;
    dx.AccelerationStructure = address;
    VkAccelerationStructureInstanceKHR vk{};
    std::memcpy(vk.transform.matrix, transform, sizeof(transform));
    vk.instanceCustomIndex = 12;
    vk.mask = 255;
    vk.accelerationStructureReference = address;

    std::ofstream output(argv[1], std::ios::binary);
    output.write(reinterpret_cast<const char*>(&dx), sizeof(dx));
    output.write(reinterpret_cast<const char*>(&vk), sizeof(vk));
    return output.good() ? 0 : 2;
}
