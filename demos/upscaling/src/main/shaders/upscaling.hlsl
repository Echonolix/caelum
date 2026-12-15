// The two APIs use upper-left window coordinates. Only SV_Position enters the
// scene equations, so the winding change of the full-screen triangle is harmless.
struct Frame {
    float2 inputSize;
    float2 displaySize;
    float2 jitter;
    float2 boxX;          // current and previous world X
    float2 eyeX;          // current and previous world X
    float focal;          // render pixels
    float farZ;
    float nearZ;
    float cut;
    float viewMode;       // 0=output, 1=color, 2=motion, 3=depth
    float directOutput;   // source has display resolution
    float transparentLayer;
    float phase;
    float displayLayer;   // 0=HUD-less, 1=premultiplied UI, 2=composite
    float rasterGrid;
};

#ifdef VULKAN
[[vk::push_constant]]
#endif
ConstantBuffer<Frame> frame : register(b0);

float4 SceneVS(uint id : SV_VertexID) : SV_Position {
    return float4(id == 1 ? 3 : -1, id == 2 ? 3 : -1, 0, 1);
}

struct Surface {
    float4 color : SV_Target0;
    float2 motion : SV_Target1;
    float depth : SV_Depth;
};

float3 background(float3 hit) {
    float3 sky = lerp(float3(0.30, 0.65, 1.1), float3(0.035, 0.10, 0.26), saturate(hit.y * 0.17));
    float3 dusk = lerp(float3(0.58, 0.27, 0.59), float3(0.06, 0.03, 0.17), saturate(hit.y * 0.18));
    float3 col = lerp(sky, dusk, frame.cut);
    float2 uv = hit.xy - float2(3.1 - 5.4 * frame.cut, 3.55);
    col += (0.15 / (0.02 + dot(uv, uv))) * lerp(float3(1, 0.90, 0.46), float3(0.5, 0.75, 1.0), frame.cut);
    float tower = floor(hit.x * 1.6);
    float roof = 1.4 + frac(abs(tower * 0.618)) * 1.35;
    if (hit.y < roof) {
        float2 window = abs(frac(hit.xy * float2(8, 11)) - 0.5);
        col = float3(0.025, 0.064, 0.13) +
            (all(window < float2(0.24, 0.22)) ? float3(0.16, 0.35, 0.46) : 0.0);
    }
    return col;
}

float panelAlpha(float2 uv) {
    return frame.transparentLayer > 0 && all(abs(uv - float2(0.79, 0.55)) < float2(0.08, 0.13)) ? 0.63 : 0.0;
}

Surface shadeScene(float4 position) {
    // Jitter is the screen-space displacement of the projected geometry. Motion is
    // between the two unjittered projections of the same surface point.
    float2 samplePoint = position.xy - frame.jitter;
    float2 uv = samplePoint / frame.inputSize;
    float3 ray = float3((samplePoint - 0.5 * frame.inputSize) * float2(1, -1) / frame.focal, 1);
    float3 eye = float3(frame.eyeX.x, 1.35, 0);
    float z = 10.0;
    float3 color = background(eye + ray * z);
    float dx = frame.eyeX.x - frame.eyeX.y;
    if (ray.y < -eye.y / z) {
        z = -eye.y / ray.y;
        float2 tile = (eye + z * ray).xz;
        float checker = frac(dot(floor(tile * 2.0), 0.5)) * 2.0;
        float2 grid = abs(frac(tile * 2.0 + 0.5) - 0.5);
        float shadow = saturate(1 - length((tile - float2(frame.boxX.x, 3.5)) * float2(1.45, 2.1)));
        color = lerp(float3(0.04, 0.075, 0.13), float3(0.21, 0.32, 0.43), checker);
        color = lerp(color, float3(0.4, 0.64, 0.74), min(grid.x, grid.y) < 0.008 ? 0.65 : 0);
        color *= (1 - 0.8 * shadow);
    }

    // Fine bars at a known distance reveal disocclusion and bilinear substitution.
    float3 rail = eye + ray * 5.2;
    float bar = abs(frac(rail.x * 6.0 + 0.5) - 0.5);
    if (z > 5.2 && rail.y > 0 && rail.y < 2.15 &&
        (bar < 0.035 || abs(rail.y - 2.12) < 0.024 || abs(rail.y - 0.3) < 0.02)) {
        color = lerp(float3(0.065, 0.14, 0.21), float3(0.83, 1.35, 1.65), saturate(rail.y / 2.1));
        z = 5.2;
    }

    // A moving enamel block. The front face has a constant and independently
    // checkable world depth. Side faces remain perspective-correct.
    float3 centre = float3(frame.boxX.x, 1.35, 3.5);
    float3 halfSize = float3(0.44, 0.44, 0.30);
    float3 d = centre - eye;
    float3 inv = rcp(float3(abs(ray.x) < 1e-7 ? 1e-7 : ray.x, abs(ray.y) < 1e-7 ? 1e-7 : ray.y, 1));
    float3 a = d * inv - halfSize * abs(inv);
    float3 b = d * inv + halfSize * abs(inv);
    float front = max(a.x, max(a.y, a.z));
    if (front <= min(z, min(b.x, min(b.y, b.z)))) {
        z = front;
        dx += frame.boxX.y - frame.boxX.x;
        float3 local = (eye + z * ray - centre) / halfSize;
        float edge = max(abs(local.x), abs(local.y));
        float highlight = saturate(1 - 17 * abs(edge - 0.89));
        float3 enamel = lerp(float3(2.0, 0.20, 0.045), float3(1.15, 0.05, 0.023), frame.cut);
        color = enamel * (0.88 + 0.12 * local.y) * (a.z == front ? 1.0 : 0.44);
        color += highlight * float3(0.72, 0.42, 0.18);
    }

    // Saturated, asymmetric fiducials survive tone mapping, motion and resizing.
    if (all(min(uv, 1 - uv) < float2(0.045, 0.06))) {
        color = uv.y < 0.5 ? (uv.x < 0.5 ? float3(1, 0, 0) : float3(0, 1, 0))
                           : (uv.x < 0.5 ? float3(0, 0, 1) : float3(1, 1, 0));
        dx = 0;
        z = 9;
    }
    if (all(abs(uv - float2(0.5, 0.098)) < float2(0.033, 0.023))) {
        color = lerp(float3(0.04, 1.5, 1.6), float3(1.6, 0.04, 1.5), frame.cut);
        dx = 0;
        z = 9;
    }
    // A translucent pane with a moving specular stripe. It changes color only,
    // leaving geometry depth and velocity on the surfaces behind it.
    float opacity = panelAlpha(uv);
    if (opacity > 0) {
        float stripe = smoothstep(0.92, 1.0, sin(80 * uv.x + 25 * uv.y + frame.phase));
        color = lerp(color, float3(0.08, 1.85, 0.75) + stripe, opacity);
    }
    Surface result;
    result.color = float4(color, 1.0);
    result.motion = float2(dx * frame.focal / z, 0);
    result.depth = frame.farZ * (z - frame.nearZ) / (z * (frame.farZ - frame.nearZ));
    return result;
}

// Optional spatial supersampling supplies a repeatable GPU load for testing
// automatic frame multipliers. Preserve centre-sample depth and motion.
Surface ScenePS(float4 position : SV_Position) {
    Surface centre = shadeScene(position);
    if (frame.rasterGrid <= 1) return centre;
    int dim = int(frame.rasterGrid);
    float4 sum = 0;
    [loop] for (int y = 0; y < dim; ++y) {
        [loop] for (int x = 0; x < dim; ++x) {
            float2 offset = (float2(x, y) + 0.5) / dim - 0.5;
            sum += shadeScene(position + float4(offset, 0, 0)).color;
        }
    }
    centre.color = sum / (dim * dim);
    return centre;
}

// The material path supplies the panel's own coverage to SR in a third MRT.
struct MaskedSurface {
    float4 color : SV_Target0;
    float2 motion : SV_Target1;
    float reactive : SV_Target2;
    float depth : SV_Depth;
};

MaskedSurface SceneMaskPS(float4 position : SV_Position) {
    Surface centre = ScenePS(position);
    MaskedSurface result;
    result.color = centre.color;
    result.motion = centre.motion;
    result.depth = centre.depth;
    result.reactive = panelAlpha((position.xy - frame.jitter) / frame.inputSize);
    return result;
}

#ifdef VULKAN
[[vk::binding(0, 0)]]
#endif
Texture2D<float4> source : register(t0);

float4 fetch(int2 p, int2 size) {
    return source.Load(int3(clamp(p, 0, size - 1), 0));
}

// A fixed calibration strip makes interpolated UI movement visible. Keep it
// separate from scene history, exposure, jitter and the moving foreground.
float4 overlay(float2 uv) {
    float2 p = (uv - float2(0.08, 0.08)) * float2(5, 16);
    if (any(p < 0) || any(p >= 1)) return 0;
    float4 panel = float4(0.012, 0.028, 0.051, 0.88);
    if (p.x < 0.034) return float4(0.12, 0.94, 0.79, 1);
    if (p.x < 0.105) return panel;
    float tick = floor((p.x - 0.105) * 15);
    float h = fmod(tick, 4) == 0 ? 0.30 : 0.16;
    if (p.x < 0.96 && frac((p.x - 0.105) * 15) < 0.48 && abs(p.y - 0.5) < h)
        return tick < 8 ? float4(0.22, 0.9, 0.84, 1) : float4(0.80, 0.91, 1, 1);
    return panel;
}

float4 DisplayPS(float4 position : SV_Position) : SV_Target0 {
    float2 dims = frame.directOutput > 0 ? frame.displaySize : frame.inputSize;
    float2 uv = position.xy / frame.displaySize;
    float4 ui = overlay(uv);
    if (frame.displayLayer == 1) return ui;
    float2 p = uv * dims - 0.5;
    int2 i = int2(floor(p));
    float2 f = frac(p);
    int2 size = int2(dims);
    float4 value = lerp(lerp(fetch(i, size), fetch(i + int2(1, 0), size), f.x),
                        lerp(fetch(i + int2(0, 1), size), fetch(i + 1, size), f.x), f.y);
    if (frame.viewMode == 2) return float4(saturate(0.5 + value.xy * 0.08), 0.5, 1);
    if (frame.viewMode == 3) {
        float z = frame.nearZ * frame.farZ / (frame.farZ - value.x * (frame.farZ - frame.nearZ));
        return float4(saturate(z * 0.1).xxx, 1);
    }
    float3 hdr = max(value.rgb, 0);
    float3 mapped = pow(hdr / (1 + hdr), 1 / 2.2);
    // During the scripted pause, draw a full-screen dimmer and menu after tone mapping.
    if (frame.displayLayer == 3) {
        float2 d = abs(uv - 0.5);
        if (d.x >= 0.144 || d.y >= 0.185) return float4(mapped * 0.34, 1);
        if (d.x > 0.141 || d.y > 0.180) return float4(0.086, 0.51, 0.54, 1);
        if (abs(d.x - 0.022) < 0.011 && abs(uv.y - 0.452) < 0.061) return float4(0.22, 0.90, 0.84, 1);
        if (d.x < 0.081 && abs(uv.y - 0.566) < 0.006) return float4(0.76, 0.88, 0.94, 1);
        if (d.x < 0.055 && abs(uv.y - 0.601) < 0.004) return float4(0.31, 0.46, 0.56, 1);
        return float4(0.038, 0.077, 0.12, 1);
    }
    return float4(frame.displayLayer == 2 ? ui.rgb + mapped * (1 - ui.a) : mapped, 1);
}
