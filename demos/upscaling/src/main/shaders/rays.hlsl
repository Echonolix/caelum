// Inline hardware ray queries use the same instanced triangle scene in DXR and Vulkan.
// The only primary-camera perturbation is the supplied reconstruction jitter.
struct RayFrame {
    float2 inputSize;
    float2 displaySize;
    float2 jitter;
    float2 boxX;
    float2 eyeX;
    float focal;
    float farZ;
    float nearZ;
    float cut;
    uint frameId;
    uint samples;
};
#ifdef VULKAN
[[vk::push_constant]]
#endif
ConstantBuffer<RayFrame> frame : register(b0);

#ifdef VULKAN
#define BIND(slot) [[vk::binding(slot, 0)]]
#define IMAGE(slot, format) [[vk::binding(slot, 0)]] [[vk::image_format(format)]]
#else
#define BIND(slot)
#define IMAGE(slot, format)
#endif

BIND(0) RaytracingAccelerationStructure world : register(t0);
IMAGE(1, "rgba16f") RWTexture2D<float4> noisy : register(u0);
IMAGE(2, "rg16f") RWTexture2D<float2> velocity : register(u1);
IMAGE(3, "r32f") RWTexture2D<float> deviceZ : register(u2);
IMAGE(4, "rgba16f") RWTexture2D<float4> diffuse : register(u3);
IMAGE(5, "rgba16f") RWTexture2D<float4> specular : register(u4);
IMAGE(6, "rgba16f") RWTexture2D<float4> normalRoughness : register(u5);
IMAGE(7, "r32f") RWTexture2D<float> hitDistance : register(u6);
IMAGE(8, "rgba16f") RWTexture2D<float4> reference : register(u7);
#ifndef VULKAN
RWTexture2D<float4> indirectSpecular : register(u8);
RWTexture2D<float> viewZ : register(u9);
RWTexture2D<float4> velocity3D : register(u10);
RWTexture2D<float4> directLighting : register(u11);
RWTexture2D<float4> denoised : register(u12);
RWTexture2D<float4> original : register(u13);
#endif

struct Hit {
    float3 p;
    float3 n;
    float t;
    uint id;
};

static const uint MOVING = 12;

Hit trace(float3 origin, float3 direction, float maxT) {
    RayDesc ray = {origin, 0.002, direction, maxT};
    RayQuery<RAY_FLAG_FORCE_OPAQUE> query;
    query.TraceRayInline(world, RAY_FLAG_NONE, 255, ray);
    while (query.Proceed()) {}
    Hit hit = (Hit)0;
    hit.id = 255;
    hit.t = maxT;
    if (query.CommittedStatus() == COMMITTED_TRIANGLE_HIT) {
        hit.id = query.CommittedInstanceID();
        hit.t = query.CommittedRayT();
        hit.p = origin + direction * hit.t;
        // Every instance is an axis-aligned, positively scaled unit cube.
        float3 q = query.CommittedObjectRayOrigin() + query.CommittedObjectRayDirection() * hit.t;
        float3 a = abs(q);
        hit.n = a.x > max(a.y, a.z) ? float3(sign(q.x), 0, 0) :
            (a.y > a.z ? float3(0, sign(q.y), 0) : float3(0, 0, sign(q.z)));
    }
    return hit;
}

bool occluded(float3 origin, float3 toLight) {
    RayDesc ray = {origin, 0.002, toLight, 0.999};
    RayQuery<RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_FORCE_OPAQUE> query;
    query.TraceRayInline(world, RAY_FLAG_NONE, 255, ray);
    while (query.Proceed()) {}
    return query.CommittedStatus() == COMMITTED_TRIANGLE_HIT;
}

struct Material {
    float3 albedo;
    float3 spec;
    float rough;
    float3 emission;
};

Material material(Hit h) {
    Material m;
    m.spec = 0.045;
    m.rough = 0.52;
    m.emission = 0;
    float3 teal = lerp(float3(0.018, 0.36, 0.38), float3(0.21, 0.11, 0.45), frame.cut);
    float3 brass = float3(0.93, 0.60, 0.19);
    m.albedo = float3(0.36, 0.44, 0.51);
    if (h.id == 0) {
        float2 tile = h.p.xz * 1.45;
        float2 edge = abs(frac(tile) - 0.5);
        float grid = smoothstep(0.468, 0.49, max(edge.x, edge.y));
        float chess = frac(dot(floor(tile), 0.5));
        m.albedo = lerp(float3(0.085, 0.14, 0.19) + 0.09 * chess, 0.014, grid);
        m.spec = lerp(float3(0.40, 0.48, 0.58), 0.06, grid);
        m.rough = 0.17 + 0.12 * chess;
    } else if (h.id == 1) {
        float pattern = step(0.75, frac(4.0 * h.p.x)) * step(0.16, frac(h.p.y * 1.6));
        m.albedo = lerp(teal, 0.025, pattern);
        m.emission = teal * (0.06 + 0.40 * step(abs(h.p.y - 2.82), 0.028));
    } else if (h.id == 2 || h.id == 3) {
        m.albedo = h.id == 2 ? teal : float3(0.37, 0.34, 0.28);
        m.emission = float3(0.13, 0.65, 0.84) * step(0.86, frac(h.p.z * 0.78)) * step(1.0, h.p.y);
    } else if (h.id == 5 || h.id == 6) {
        m.albedo = 0.05;
        m.emission = h.id == 5 ? float3(4.8, 3.9, 2.8) : float3(0.95, 2.0, 3.7);
    } else if (h.id >= 7 && h.id < MOVING) {
        m.albedo = h.id % 2 == 1 ? 0.12 * brass : teal * 1.3;
        m.spec = h.id % 2 == 1 ? 0.48 * brass : 0.12;
        m.rough = 0.22;
        m.emission = float3(0.08, 0.45, 0.62) * step(0.96, frac(h.p.y * 2.2));
    } else if (h.id == MOVING) {
        m.albedo = float3(0.88, 0.055, 0.018);
        m.spec = float3(0.09, 0.046, 0.03);
        m.rough = 0.26;
        float2 local = abs(h.p.xy - float2(frame.boxX.x, 1.35));
        m.emission = float3(0.28, 0.01, 0.002) + float3(0.86, 0.31, 0.06) *
            (1 - smoothstep(0.002, 0.013, abs(max(local.x, local.y) - 0.373)));
    }
    return m;
}

uint mixBits(uint v) {
    v ^= v >> 16;
    v *= 0x7feb352d;
    v ^= v >> 15;
    v *= 0x846ca68b;
    return v ^ (v >> 16);
}

float random01(inout uint state) {
    state = mixBits(state + 0x9e3779b9);
    return float(state >> 8) * (1.0 / 16777216.0);
}

struct Lighting {
    float3 direct;
    float3 indirect;
    float distance;
};

// A bounded area light and rough reflected rays use independent random dimensions.
// The indirect signal has not yet been multiplied by the first-hit specular albedo.
Lighting lighting(Hit h, Material m, float3 ray, inout uint rng) {
    float u = random01(rng);
    float v = random01(rng);
    float3 light = float3(lerp(-1.4, 1.2, frame.cut) + (u - 0.5) * 2.52,
        4.25, 1.72 + (v - 0.5) * 1.62);
    float3 start = h.p + h.n * 0.003;
    float3 toLight = light - start;
    float visibility = occluded(start, toLight) ? 0 : 1;
    float energy = max(0, dot(h.n, normalize(toLight))) * 2.3 / (1 + 0.032 * dot(toLight, toLight));
    float3 key = lerp(float3(1.0, 0.91, 0.72), float3(0.72, 0.85, 1.0), frame.cut);
    float3 direct = m.emission + m.albedo * (float3(0.26, 0.32, 0.37) + energy * key * visibility);

    float3 reflected = reflect(ray, h.n);
    float3 axis = abs(reflected.y) > 0.95 ? float3(0, 0, 1) : float3(0, 1, 0);
    float3 tangent = normalize(cross(reflected, axis));
    float3 bitangent = cross(tangent, reflected);
    float angle = random01(rng) * 6.283185307;
    float w = random01(rng);
    float radius = m.rough * m.rough * sqrt(w / max(0.035, 1 - w));
    float3 direction = normalize(reflected + radius * (tangent * cos(angle) + bitangent * sin(angle)));
    direction = dot(direction, h.n) <= 0 ? reflected : direction;
    Hit other = trace(start, direction, frame.farZ);
    float3 radiance = float3(0.19, 0.24, 0.32);
    if (other.id != 255) {
        Material second = material(other);
        float factor = saturate(dot(other.n, normalize(light - other.p)));
        radiance = second.emission + second.albedo * (0.45 + 1.35 * factor);
    }
    Lighting result = {direct, radiance, other.t};
    return result;
}

float3 camera(float2 pixel, float2 dims) {
    return normalize(float3((pixel - dims * 0.5) * float2(1, -1) / (frame.focal * dims.y / frame.inputSize.y), 1));
}

float3 eye() { return float3(frame.eyeX.x, 1.35, 0); }

void renderSample(uint2 pixel, bool amd) {
    if (any(pixel >= uint2(frame.inputSize))) return;
    uint state = mixBits(0x5bd1e995 ^ (pixel.x + pixel.y * 65537) ^ (frame.frameId * 0x23ad95b7));
    float3 ray = camera(pixel + 0.5 - frame.jitter, frame.inputSize);
    Hit h = trace(eye(), ray, frame.farZ);
    Material m = material(h);
    Lighting light = lighting(h, m, ray, state);
    float4 value = float4(light.direct + light.indirect * m.spec, 1);
    float z = h.id == 255 ? frame.farZ : h.p.z;
    float dx = frame.eyeX.x - frame.eyeX.y + (h.id == MOVING ? frame.boxX.y - frame.boxX.x : 0);
    float2 mv = float2(dx * frame.focal / z, 0);
    noisy[pixel] = value;
    velocity[pixel] = mv;
    deviceZ[pixel] = frame.farZ * (1 - frame.nearZ / z) / (frame.farZ - frame.nearZ);
    diffuse[pixel] = float4(m.albedo, 1);
    specular[pixel] = float4(m.spec, 1);
    normalRoughness[pixel] = float4(h.n, m.rough);
    hitDistance[pixel] = min(light.distance, frame.farZ);
#ifndef VULKAN
    if (amd) {
        float2 oct = h.n.xy / max(1.e-7, dot(abs(h.n), float3(1, 1, 1)));
        if (h.n.z < 0) oct = (1 - abs(oct.yx)) * float2(oct.x < 0 ? -1 : 1, oct.y < 0 ? -1 : 1);
        normalRoughness[pixel] = float4(oct * 0.5 + 0.5, m.rough, 0);
        indirectSpecular[pixel] = float4(light.indirect, light.distance);
        directLighting[pixel] = float4(light.direct, 1);
        viewZ[pixel] = z;
        // No model or camera motion along Z in this scene.
        velocity3D[pixel] = float4(mv / frame.inputSize, 0, 0);
        original[pixel] = value;
    }
#endif
}

[numthreads(8, 8, 1)]
void RayCS(uint3 id : SV_DispatchThreadID) { renderSample(id.xy, false); }

[numthreads(8, 8, 1)]
void ReferenceCS(uint3 id : SV_DispatchThreadID) {
    uint2 p = id.xy;
    if (any(p >= uint2(frame.displaySize))) return;
    uint state = mixBits(0x98584b97 ^ (p.x + p.y * 65537));
    float3 sum = 0;
    for (uint i = 0; i < frame.samples; ++i) {
        float x = random01(state);
        float y = random01(state);
        float3 ray = camera(p + float2(x, y), frame.displaySize);
        Hit h = trace(eye(), ray, frame.farZ);
        Material m = material(h);
        Lighting light = lighting(h, m, ray, state);
        sum += light.direct + light.indirect * m.spec;
    }
    reference[p] = float4(sum / frame.samples, 1);
}

#ifndef VULKAN
[numthreads(8, 8, 1)]
void IndirectCS(uint3 id : SV_DispatchThreadID) { renderSample(id.xy, true); }

[numthreads(8, 8, 1)]
void ComposeCS(uint3 id : SV_DispatchThreadID) {
    if (any(id.xy >= uint2(frame.inputSize))) return;
    float3 indirect = denoised[id.xy].rgb * specular[id.xy].rgb;
    noisy[id.xy] = float4(directLighting[id.xy].rgb + indirect, 1);
}
#endif
