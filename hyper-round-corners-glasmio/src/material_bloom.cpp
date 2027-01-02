#include "material_bloom.h"

#include "bloom_shader_anchors.h"
#include "continuous_shape.h"

#include <android/log.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstring>
#include <memory>
#include <string>
#include <string_view>
#include <utility>

namespace {

using hyperround::Rect;

constexpr char kLogTag[] = "HyperRoundCorners";
constexpr std::size_t kCornerRadii = 84;
constexpr std::size_t kSmoothCorners = 100;
constexpr std::size_t kBloomParamSize = 104;
constexpr std::size_t kFilterEffect = 16;
constexpr std::size_t kFilterSize = 24;
constexpr std::size_t kStringData = 8;
constexpr float kMinCircleExtension = 0.5f / 4096.0f;
// Global Glasmio G2 minimum radius of curvature is rho_min = 0.56046 across all (h, v) in [0, 1]^2,
// so single-segment Voronoi partitioning is exact for inset < 0.52.
constexpr float kSingleSegmentGuard = 0.52f;

struct ShaderResult {
    void* effect = nullptr;
    const void* error = nullptr;

    ShaderResult() = default;
    ShaderResult(const ShaderResult&) = delete;
    ShaderResult& operator=(const ShaderResult&) = delete;
    ~ShaderResult();
};

// On AArch64, each SkRect is a four-float aggregate. The nontrivial image
// smart pointer and the 104-byte BloomStrokeParam are passed indirectly.
using DrawBloomImage = void (*)(void*, void*, Rect, Rect, const void*, void*, void*);
using MakeString = void (*)(void*, const char*, std::size_t);
using DestroyString = void (*)(void*);
using MakeShaderEffect = ShaderResult (*)(void*);
using DestroyEffectResult = void (*)(ShaderResult*);

void* originalDrawBloomImage;
MakeString makeString;
DestroyString destroyString;
MakeShaderEffect makeShaderEffect;
DestroyEffectResult destroyEffectResult;
std::string_view stockShader;
hyperround::BloomDepthFields depthFields;

ShaderResult::~ShaderResult() {
    if (effect || error) {
        destroyEffectResult(this);
    }
}

template <typename T>
T readValue(const void* address, std::size_t offset = 0) {
    T value;
    std::memcpy(&value, static_cast<const std::byte*>(address) + offset, sizeof(value));
    return value;
}

// Glasmio G2 continuous-curvature bivariate polynomials matching continuous_shape.cpp
// bit-for-bit without cubic/quartic Newton solves on GPU.
constexpr std::string_view kDistanceCommon = R"(
float hrGlasmioX3(float h, float v) {
    float h2 = h * h;
    float v2 = v * v;
    return 0.07599237
        + 0.00119242 * h + 0.02506027 * v
        + 0.00003268 * h2 + 0.00090186 * h * v - 0.00619928 * v2
        + 0.00000099 * h2 * h - 0.00000499 * h2 * v - 0.00047485 * h * v2 + 0.00115930 * v2 * v;
}

float hrGlasmioY3(float h, float v) {
    float h2 = h * h;
    float v2 = v * v;
    return 0.61760214
        - 0.00061948 * h - 0.04495384 * v
        - 0.00008483 * h2 - 0.00243020 * h * v + 0.01136522 * v2
        - 0.00000267 * h2 * h + 0.00000319 * h2 * v + 0.00110743 * h * v2 - 0.00214050 * v2 * v;
}

float hrGlasmioY1(float h, float v) {
    float h2 = h * h;
    float v2 = v * v;
    float v3 = v2 * v;
    float v4 = v2 * v2;
    return 0.96522121
        - 0.00391784 * h - 0.65870661 * v
        + 0.00003237 * h2 - 0.00232198 * h * v + 2.97971797 * v2
        + 0.00007295 * h2 * h - 0.00065275 * h2 * v - 0.00037397 * h * v2 - 2.01407050 * v3
        - 0.33326334 * v4 + 0.42892549 * v4 * v;
}

float hrGlasmioL3(float h, float v) {
    float h2 = h * h;
    float v2 = v * v;
    return 0.26547503
        - 0.02456041 * h - 0.02155920 * v
        + 0.00564726 * h2 - 0.00187388 * h * v + 0.00437546 * v2
        - 0.00095685 * h2 * h + 0.00046985 * h2 * v + 0.00042166 * h * v2 - 0.00068125 * v2 * v;
}
)";

// Single-segment projection for inset < 0.52 < rho_min = 0.56046, where ||C(t) - p||^2
// is strictly convex on the chosen Voronoi segment. Branchless clamped 4-step Newton
// matches bisection+endpoint projection while cutting Adreno QGLC cold compile time in half.
constexpr std::string_view kSingleProjectHelper = R"(
float4 hrBloomProject(float2 p, float2 p0, float2 p1, float2 p2, float2 p3) {
    float4 cx = float4(p3.x - 3.0 * p2.x + 3.0 * p1.x - p0.x,
                       3.0 * (p2.x - 2.0 * p1.x + p0.x),
                       3.0 * (p1.x - p0.x),
                       p0.x);
    float4 cy = float4(p3.y - 3.0 * p2.y + 3.0 * p1.y - p0.y,
                       3.0 * (p2.y - 2.0 * p1.y + p0.y),
                       3.0 * (p1.y - p0.y),
                       p0.y);
    float2 ch = p3 - p0;
    float t = clamp(dot(p - p0, ch) / max(dot(ch, ch), 1e-12), 0.0, 1.0);
    for (int i = 0; i < 4; ++i) {
        float2 q = float2(((cx.x * t + cx.y) * t + cx.z) * t + cx.w,
                          ((cy.x * t + cy.y) * t + cy.z) * t + cy.w);
        float2 d1 = float2((3.0 * cx.x * t + 2.0 * cx.y) * t + cx.z,
                           (3.0 * cy.x * t + 2.0 * cy.y) * t + cy.z);
        float2 d2 = float2(6.0 * cx.x * t + 2.0 * cx.y,
                           6.0 * cy.x * t + 2.0 * cy.y);
        float2 diff = q - p;
        float f1 = dot(diff, d1);
        float f2 = dot(d1, d1) + dot(diff, d2);
        t = clamp(t - f1 / max(f2, 1e-6), 0.0, 1.0);
    }
    float2 q = float2(((cx.x * t + cx.y) * t + cx.z) * t + cx.w,
                      ((cy.x * t + cy.y) * t + cy.z) * t + cy.w);
    float2 d1 = float2((3.0 * cx.x * t + 2.0 * cx.y) * t + cx.z,
                       (3.0 * cy.x * t + 2.0 * cy.y) * t + cy.z);
    float2 off = p - q;
    float sq = dot(off, off);
    float sgn = (off.x * (-d1.y) + off.y * d1.x) >= 0.0 ? 1.0 : -1.0;
    return float4(sq, off.x, off.y, sgn);
}
)";

constexpr std::string_view kMultiProjectHelper = R"(
float4 hrBloomProject(float2 p, float2 p0, float2 p1, float2 p2, float2 p3) {
    float4 cx = float4(p3.x - 3.0 * p2.x + 3.0 * p1.x - p0.x,
                       3.0 * (p2.x - 2.0 * p1.x + p0.x),
                       3.0 * (p1.x - p0.x),
                       p0.x);
    float4 cy = float4(p3.y - 3.0 * p2.y + 3.0 * p1.y - p0.y,
                       3.0 * (p2.y - 2.0 * p1.y + p0.y),
                       3.0 * (p1.y - p0.y),
                       p0.y);
    float2 ch = p3 - p0;
    float lo = 0.0;
    float hi = 1.0;
    float t = clamp(dot(p - p0, ch) / max(dot(ch, ch), 1e-12), 0.0, 1.0);
    for (int i = 0; i < 4; ++i) {
        float2 q = float2(((cx.x * t + cx.y) * t + cx.z) * t + cx.w,
                          ((cy.x * t + cy.y) * t + cy.z) * t + cy.w);
        float2 d1 = float2((3.0 * cx.x * t + 2.0 * cx.y) * t + cx.z,
                           (3.0 * cy.x * t + 2.0 * cy.y) * t + cy.z);
        float2 d2 = float2(6.0 * cx.x * t + 2.0 * cx.y,
                           6.0 * cy.x * t + 2.0 * cy.y);
        float2 diff = q - p;
        float f1 = dot(diff, d1);
        float f2 = dot(d1, d1) + dot(diff, d2);
        lo = f1 < 0.0 ? max(lo, t) : lo;
        hi = f1 >= 0.0 ? min(hi, t) : hi;
        float nt = t - f1 / (abs(f2) > 1e-6 ? f2 : 1.0);
        t = (f2 > 1e-6 && nt >= lo && nt <= hi) ? nt : 0.5 * (lo + hi);
    }
    float2 q = float2(((cx.x * t + cx.y) * t + cx.z) * t + cx.w,
                      ((cy.x * t + cy.y) * t + cy.z) * t + cy.w);
    float2 d1 = float2((3.0 * cx.x * t + 2.0 * cx.y) * t + cx.z,
                       (3.0 * cy.x * t + 2.0 * cy.y) * t + cy.z);
    float2 off = p - q;
    float sq = dot(off, off);
    float2 off0 = p - p0;
    float sq0 = dot(off0, off0);
    if (sq0 < sq) {
        sq = sq0;
        off = off0;
        d1 = float2(cx.z, cy.z);
    }
    float2 off1 = p - p3;
    float sq1 = dot(off1, off1);
    if (sq1 < sq) {
        sq = sq1;
        off = off1;
        d1 = 3.0 * (p3 - p2);
    }
    float sgn = (off.x * (-d1.y) + off.y * d1.x) >= 0.0 ? 1.0 : -1.0;
    return float4(sq, off.x, off.y, sgn);
}
)";

constexpr std::string_view kEdgePrefix = R"(
float3 hrBloomEdge(float2 pixel, float2 halfView, float radius, float effectDepth) {
    float longHalf = max(halfView.x, halfView.y);
    float shortHalf = min(halfView.x, halfView.y);
    // Match the 1/4096 shape grid for Glasmio REACH = 1.52866495 (extension = 0.52866495).
    float2 extension = clamp((float2(longHalf, shortHalf) - radius) / (0.52866495 * radius), 0.0, 1.0);
    float2 scaled = extension * 4096.0;
    float2 whole = floor(scaled);
    float2 quantized = (whole + step(float2(0.5), scaled - whole)) / 4096.0;
    float h = quantized.x;
    float v = quantized.y;
    float sx = 1.0 + 0.52866495 * h;
    float sy = 1.0 + 0.52866495 * v;
    float p0x = 1.0 - sx;
    float p9y = -sy;

    float2 offset = pixel - halfView;
    bool vertical = halfView.y > halfView.x;
    float2 canonical = vertical ? abs(offset.yx) : abs(offset);
    float2 center = float2(longHalf - radius, shortHalf);
    float2 p = (canonical - center) / radius;
    float3 edge;
    if (p.x <= p0x && (p.y > p9y || p.y >= p.x - 1.0)) {
        edge = float3(p.y, 0.0, 1.0);
    } else if (p.y <= p9y) {
        edge = float3(p.x - 1.0, 1.0, 0.0);
    } else {
        float x3 = hrGlasmioX3(h, v);
        float y3 = hrGlasmioY3(h, v);
        float x6 = hrGlasmioY3(v, h);
        float y6 = hrGlasmioX3(v, h);
        float2 p0 = float2(p0x, 0.0);
        float2 p3 = float2(1.0 - x6, -y6);
        float2 p6 = float2(1.0 - x3, -y3);
        float2 p9 = float2(1.0, p9y);

        // Chords P0-P3, P3-P6, P6-P9 lie strictly inside the convex corner curve,
        // so any point at least inset inside all three chords is at least inset inside the curve.
        float inset = (effectDepth + 0.001) / radius;
        if (p.y <= -inset && p.x <= 1.0 - inset) {
            float2 e0 = p3 - p0;
            float2 n0 = float2(-e0.y, e0.x) * inversesqrt(max(dot(e0, e0), 1e-12));
            float2 e1 = p6 - p3;
            float2 n1 = float2(-e1.y, e1.x) * inversesqrt(max(dot(e1, e1), 1e-12));
            float2 e2 = p9 - p6;
            float2 n2 = float2(-e2.y, e2.x) * inversesqrt(max(dot(e2, e2), 1e-12));
            if (max(max(dot(p - p0, n0), dot(p - p3, n1)), dot(p - p6, n2)) <= -inset) {
                return float3(-effectDepth, 0.0, 1.0);
            }
        }

        float y2 = y3 + x3 * 2.41421356;
        float y1 = clamp(hrGlasmioY1(h, v), y2, sy);
        float x7 = x6 + y6 * 2.41421356;
        float x8 = clamp(hrGlasmioY1(v, h), x7, sx);
        float l3 = hrGlasmioL3(h, v);
        float l6 = hrGlasmioL3(v, h);
        float2 p1 = float2(1.0 - x8, 0.0);
        float2 p2 = float2(1.0 - x7, 0.0);
        float2 p4 = float2(p3.x + l6 * 0.92387953, p3.y - l6 * 0.38268343);
        float2 p5 = float2(p6.x - l3 * 0.38268343, p6.y + l3 * 0.92387953);
        float2 p7 = float2(1.0, -y2);
        float2 p8 = float2(1.0, -y1);
)";

constexpr std::string_view kEdgeSingleBody = R"(
        float s3 = dot(p - p3, float2(0.92387953, -0.38268343));
        float s6 = dot(p - p6, float2(0.38268343, -0.92387953));
        float2 aPt = s3 <= 0.0 ? p0 : (s6 >= 0.0 ? p6 : p3);
        float2 bPt = s3 <= 0.0 ? p1 : (s6 >= 0.0 ? p7 : p4);
        float2 cPt = s3 <= 0.0 ? p2 : (s6 >= 0.0 ? p8 : p5);
        float2 dPt = s3 <= 0.0 ? p3 : (s6 >= 0.0 ? p9 : p6);
        float4 best = hrBloomProject(p, aPt, bPt, cPt, dPt);
)";

constexpr std::string_view kEdgeMultiBody = R"(
        int segStart = 0;
        int segEnd = 2;
        if (inset < 0.52) {
            float s3 = dot(p - p3, float2(0.92387953, -0.38268343));
            float s6 = dot(p - p6, float2(0.38268343, -0.92387953));
            segStart = s3 <= 0.0 ? 0 : (s6 >= 0.0 ? 2 : 1);
            segEnd = segStart;
        }
        float4 best = float4(1e30, 0.0, 0.0, 0.0);
        for (int s = 0; s < 3; ++s) {
            if (s < segStart || s > segEnd) {
                continue;
            }
            float2 aPt = s == 0 ? p0 : (s == 1 ? p3 : p6);
            float2 bPt = s == 0 ? p1 : (s == 1 ? p4 : p7);
            float2 cPt = s == 0 ? p2 : (s == 1 ? p5 : p8);
            float2 dPt = s == 0 ? p3 : (s == 1 ? p6 : p9);
            float4 cand = hrBloomProject(p, aPt, bPt, cPt, dPt);
            if (cand.x < best.x) {
                best = cand;
            }
        }
)";

constexpr std::string_view kEdgeSuffix = R"(
        float len = sqrt(best.x);
        float2 normal = len > 0.0001 ? (best.w / len) * best.yz : float2(0.70710678, 0.70710678);
        edge = float3(best.w * len, normal);
    }
    edge.x *= radius;
    if (vertical) {
        edge.yz = edge.zy;
    }
    edge.yz *= float2(offset.x < 0.0 ? -1.0 : 1.0,
                      offset.y < 0.0 ? -1.0 : 1.0);
    return edge;
}
)";

constexpr std::string_view kLightNormal = R"(
float3 hrBloomLightNormal(float3 edge, float radius) {
    if (radius <= 0.0 || edge.x <= -radius) {
        return float3(0.0, 0.0, -1.0);
    }
    float depth = smoothstep(-radius, 0.0, edge.x);
    float z = sqrt(max(0.0, radius * radius - depth * depth));
    float3 normal = float3(edge.yz * (radius + edge.x), -z);
    return normalize(normal);
}
)";

using hyperround::kStockMaskTexDecl;
using hyperround::kStockInterpDecls;
using hyperround::kStockGetMaskAlpha;
using hyperround::kStockMaskBlock;
using hyperround::kStockNormalLines;

constexpr std::string_view kNewMaskBlock = R"(            float3 hrEdge = float3(0.0);
            // bloomEffect requires all four corner radii to match, so originRadiusArr.x is uniform
            // and lets GPU compilers hoist corner curve setup into the uniform preamble.
            float hrRadius = min(originRadiusArr.x, min(uHalfView.x, uHalfView.y));
            bool hrContinuous = hrRadius > 0.0;
            if (hrContinuous) {
                float hrEffectDepth = max(1.0, max(uStrokeWidth, uInnerBlurRadius));
                hrEdge = hrBloomEdge(fragcoord, uHalfView, hrRadius, hrEffectDepth);
                outMask = smoothstep(0.0, -1.0, hrEdge.x);
                strokeAlpha = smoothstep(-uStrokeWidth, -uStrokeWidth + 1.0, hrEdge.x);
            } else {
                float sdf = roundedBoxSDF(xy, uHalfView, originRadius);
                outMask = smoothstep(0.0, -1.0, sdf);
                strokeAlpha = smoothstep(-uStrokeWidth, -uStrokeWidth + 1.0, sdf);
            })";

constexpr std::string_view kNewNormalLines =
    "            vec3 n = hrContinuous ? hrBloomLightNormal(hrEdge, uInnerBlurRadius) :\n"
    "                getNormal(fragcoord, roundedBoxSDF(xy, uHalfView, originRadius), R);";

constexpr std::string_view kStockBlurFetch = "            half4 blurBg = blurTex.eval(fragcoord);\n";
constexpr std::string_view kStockCenterReturn =
    "            if (all(lessThan(xy, centerRect))) {\n"
    "                return blurBg;\n"
    "            }";
constexpr std::string_view kDeferredCenterReturn =
    "            if (all(lessThan(xy, centerRect))) {\n"
    "                return blurTex.eval(fragcoord);\n"
    "            }";

constexpr std::string_view kStockDimInLinear = R"(        half dimInLinear(half srgbInput) {
            // sRGB -> linear
            half linear;
            if (srgbInput <= 0.04045) {
                linear = srgbInput / 12.92;
            } else {
                linear = pow((srgbInput + 0.055) / 1.055, 2.4);
            }
            // dim in linear space
            linear *= uSdrHdrRatio;
            // linear -> sRGB
            half srgbOutput;
            if (linear <= 0.0031308) {
                srgbOutput = 12.92 * linear;
            } else {
                srgbOutput = 1.055 * pow(linear, 1.0 / 2.4) - 0.055;
            }
            return srgbOutput;
        })";

constexpr std::string_view kVectorDimInLinear = R"(        half3 dimInLinear3(half3 srgbInput) {
            half3 linear = mix(
                pow((max(srgbInput, half3(0.04045)) + half(0.055)) / half(1.055), half3(2.4)),
                srgbInput / half(12.92),
                step(srgbInput, half3(0.04045)));
            linear *= half(uSdrHdrRatio);
            return mix(
                half(1.055) * pow(max(linear, half3(0.0031308)), half3(1.0 / 2.4)) - half(0.055),
                half(12.92) * linear,
                step(linear, half3(0.0031308)));
        })";

constexpr std::string_view kStockBlendDim =
    "            if (uSdrHdrRatio < 1.0) {\n"
    "                sc.r = dimInLinear(sc.r);\n"
    "                sc.g = dimInLinear(sc.g);\n"
    "                sc.b = dimInLinear(sc.b);\n"
    "            }";
constexpr std::string_view kVectorBlendDim =
    "            if (uSdrHdrRatio < 1.0) {\n"
    "                sc = dimInLinear3(sc);\n"
    "            }";

constexpr std::string_view kReferenceMask = R"(            float hrRadius = min(originRadiusArr.x, min(uHalfView.x, uHalfView.y));
            float hrEffectDepth = max(1.0, max(uStrokeWidth, uInnerBlurRadius));
            float3 hrEdge = hrBloomEdge(fragcoord, uHalfView, hrRadius, hrEffectDepth);
            if (hrEdge.x >= 0.0) {
                return half4(0.0);
            }
            half4 blurBg = blurTex.eval(fragcoord);
            if (hrEdge.x <= -hrEffectDepth) {
                half a = blurBg.a;
                blurBg.rgb = ((blurBg.rgb * a) * a) * a;
                return clamp(blurBg, 0.0, 1.0);
            }
            outMask = smoothstep(0.0, -1.0, hrEdge.x);
            strokeAlpha = smoothstep(-uStrokeWidth, -uStrokeWidth + 1.0, hrEdge.x);)";

constexpr std::string_view kReferenceMaskEager = R"(            float hrRadius = min(originRadiusArr.x, min(uHalfView.x, uHalfView.y));
            float hrEffectDepth = max(1.0, max(uStrokeWidth, uInnerBlurRadius));
            float3 hrEdge = hrBloomEdge(fragcoord, uHalfView, hrRadius, hrEffectDepth);
            if (hrEdge.x >= 0.0) {
                return half4(0.0);
            }
            if (hrEdge.x <= -hrEffectDepth) {
                half a = blurBg.a;
                blurBg.rgb = ((blurBg.rgb * a) * a) * a;
                return clamp(blurBg, 0.0, 1.0);
            }
            outMask = smoothstep(0.0, -1.0, hrEdge.x);
            strokeAlpha = smoothstep(-uStrokeWidth, -uStrokeWidth + 1.0, hrEdge.x);)";

using hyperround::findShaderLine;

bool replaceUnique(std::string& source, std::string_view from, std::string_view to) {
    const auto position = findShaderLine(source, from);
    if (position == std::string::npos || findShaderLine(source, from, position + from.size()) != std::string::npos) {
        return false;
    }
    source.replace(position, from.size(), to);
    return true;
}

const std::string& shaderBody() {
    static const std::string body = [] {
        std::string b(stockShader);
        const bool reference = hyperround::isReferenceBloomShader(stockShader);
        const bool deferFetch = reference &&
            findShaderLine(b, kStockBlurFetch) != std::string::npos &&
            findShaderLine(b, kStockCenterReturn) != std::string::npos;
        // Remove the top-of-main blurTex.eval BEFORE kReferenceMask inserts the deferred fetch,
        // otherwise replaceUnique would see two copies and fail.
        if (deferFetch) {
            if (!replaceUnique(b, kStockBlurFetch, "") ||
                !replaceUnique(b, kStockCenterReturn, kDeferredCenterReturn)) {
                return std::string{};
            }
        }
        if (!replaceUnique(b, kStockMaskTexDecl, "") ||
            !replaceUnique(b, kStockInterpDecls, "") ||
            !replaceUnique(b, kStockGetMaskAlpha, "") ||
            !replaceUnique(b, kStockMaskBlock,
                           reference ? (deferFetch ? kReferenceMask : kReferenceMaskEager) : kNewMaskBlock) ||
            !replaceUnique(b, kStockNormalLines, reference
                ? "            vec3 n = hrBloomLightNormal(hrEdge, uInnerBlurRadius);" : kNewNormalLines)) {
            return std::string{};
        }
        if (reference) {
            // Vectorize HDR dimming (9 scalar if/pow blocks -> 3 vector ops, 0-ULP in FP16).
            if (findShaderLine(b, kStockDimInLinear) != std::string::npos &&
                findShaderLine(b, kStockBlendDim) != std::string::npos) {
                replaceUnique(b, kStockDimInLinear, kVectorDimInLinear);
                replaceUnique(b, kStockBlendDim, kVectorBlendDim);
            }
            constexpr std::array<std::string_view, 4> boundaries{
                "        const mat4 color_stops =", "        half4 blend(half4 src, half4 dst) {",
                "        half4 gradient(in half t) {", "        half4 main(vec2 fragcoord) {"
            };
            std::array<std::size_t, boundaries.size()> positions;
            bool removable = true;
            for (std::size_t i = 0; i < boundaries.size(); ++i) {
                const auto boundary = boundaries[i];
                const auto pos = findShaderLine(b, boundary);
                if (pos == std::string::npos || (i > 0 && pos <= positions[i - 1]) ||
                    findShaderLine(b, boundary, pos + boundary.size()) != std::string::npos) {
                    removable = false;
                    break;
                }
                positions[i] = pos;
            }
            if (removable) {
                // Erases dead gradient, getStroke, roundedBoxSDF, and getNormal in one span.
                b.erase(positions[2], positions[3] - positions[2]);
                b.erase(positions[0], positions[1] - positions[0]);
            }
        }
        return b;
    }();
    return body;
}

std::unique_ptr<ShaderResult> compileBloomEffect(bool singleSegment) {
    const hyperround::HwuiTraceSection trace(singleSegment ? "HRC Bloom compile single"
                                                           : "HRC Bloom compile multi");
    const auto& body = shaderBody();
    if (body.empty()) {
        return {};
    }
    const auto projectHelper = singleSegment ? kSingleProjectHelper : kMultiProjectHelper;
    const auto edgeBody = singleSegment ? kEdgeSingleBody : kEdgeMultiBody;
    std::string source;
    source.reserve(kDistanceCommon.size() + projectHelper.size() + kEdgePrefix.size() +
                   edgeBody.size() + kEdgeSuffix.size() + kLightNormal.size() + body.size());
    source.append(kDistanceCommon);
    source.append(projectHelper);
    source.append(kEdgePrefix);
    source.append(edgeBody);
    source.append(kEdgeSuffix);
    source.append(kLightNormal);
    source.append(body);

    void* skString = nullptr;
    makeString(&skString, source.data(), source.size());
    auto result = makeShaderEffect(&skString);
    destroyString(&skString);
    if (!result.effect) {
        if (result.error) {
            const auto* message = static_cast<const char*>(result.error) + kStringData;
            __android_log_print(ANDROID_LOG_WARN, kLogTag, "Material bloom shader failed: %.160s",
                                message);
        }
        return {};
    }
    auto holder = std::make_unique<ShaderResult>();
    holder->effect = std::exchange(result.effect, nullptr);
    if (hyperround::hwuiDiagnosticsEnabled()) {
        __android_log_print(ANDROID_LOG_DEBUG, kLogTag,
                            "Built universal continuous material bloom shader (%s)",
                            singleSegment ? "single" : "multi");
    }
    return holder;
}

void* universalBloomEffect(bool singleSegment) {
    if (singleSegment) {
        static const auto effect = compileBloomEffect(true);
        return effect ? effect->effect : nullptr;
    }
    static const auto effect = compileBloomEffect(false);
    return effect ? effect->effect : nullptr;
}

void* bloomEffect(const Rect& destination, const void* params) {
    const float width = destination.right - destination.left;
    const float height = destination.bottom - destination.top;
    const float shortHalf = std::min(width, height) * 0.5f;
    const float longHalf = std::max(width, height) * 0.5f;
    const auto radii = readValue<std::array<float, 4>>(params, kCornerRadii);
    const float radius = radii.front();
    if (!std::isfinite(width) || !std::isfinite(height) || !std::isfinite(radius) ||
        shortHalf < 1.0f || longHalf > 16384.0f || radius < 1.0f ||
        !std::all_of(radii.begin() + 1, radii.end(), [radius](float value) { return value == radius; })) {
        return nullptr;
    }

    const bool smooth = readValue<std::uint32_t>(params, kSmoothCorners) == 1;
    const bool capsule = shortHalf - radius <= 1.0f && longHalf - shortHalf > 1.0f;
    if (!smooth && !capsule) {
        return nullptr;
    }

    const float clampedRadius = std::min(radius, shortHalf);
    if ((longHalf - clampedRadius) / clampedRadius < kMinCircleExtension) {
        return nullptr;
    }
    bool singleSegment = false;
    if (depthFields.verified()) {
        const float strokeWidth = readValue<float>(params, depthFields.strokeWidth);
        const float innerBlurRadius = readValue<float>(params, depthFields.innerBlurRadius);
        if (std::isfinite(strokeWidth) && std::isfinite(innerBlurRadius)) {
            const float effectDepth = std::max(1.0f, std::max(strokeWidth, innerBlurRadius));
            singleSegment = effectDepth + 0.001f < kSingleSegmentGuard * clampedRadius;
        }
    }
    return universalBloomEffect(singleSegment);
}

void replaceDrawBloomImage(void* self, void* canvas, Rect source, Rect destination,
                           const void* image, void* paint, void* params) {
    const auto original = reinterpret_cast<DrawBloomImage>(originalDrawBloomImage);
    static std::atomic<unsigned> traceReports;
    if (params && hyperround::hwuiDiagnosticsEnabled() &&
        traceReports.load(std::memory_order_relaxed) < 16 &&
        traceReports.fetch_add(1, std::memory_order_relaxed) < 16) {
        const auto r = readValue<std::array<float, 4>>(params, kCornerRadii);
        __android_log_print(ANDROID_LOG_DEBUG, kLogTag,
                            "Bloom material %.1fx%.1f radii %.2f %.2f %.2f %.2f smooth=%u image=%d",
                            destination.right - destination.left, destination.bottom - destination.top,
                            r[0], r[1], r[2], r[3], readValue<std::uint32_t>(params, kSmoothCorners),
                            image && readValue<void*>(image));
    }
    if (params && image && readValue<void*>(image) && readValue<void*>(self, kFilterEffect)) {
        if (void* effect = bloomEffect(destination, params)) {
            const hyperround::HwuiTraceSection trace("HRC Bloom draw");
            // Keep OEM's shared filter singleton untouched and clear the smooth flag
            // in a local copy so drawImage skips unused OEM maskTex/interp uniform setup.
            alignas(8) std::array<std::byte, kFilterSize> filter;
            std::memcpy(filter.data(), self, filter.size());
            std::memcpy(filter.data() + kFilterEffect, &effect, sizeof(effect));
            alignas(8) std::array<std::byte, kBloomParamSize> localParams;
            std::memcpy(localParams.data(), params, localParams.size());
            constexpr std::uint32_t kZero = 0;
            std::memcpy(localParams.data() + kSmoothCorners, &kZero, sizeof(kZero));
            original(filter.data(), canvas, source, destination, image, paint, localParams.data());
            return;
        }
    }
    original(self, canvas, source, destination, image, paint, params);
}

} // namespace

hyperround::InstallResult hyperround::installMaterialBloomHook(const HookBackend& backend,
                                                               const HwuiProfile& profile) {
    auto* filter = profile.get(HwuiFunction::BloomDraw);
    makeString = profile.get<MakeString>(HwuiFunction::StringCreate);
    destroyString = profile.get<DestroyString>(HwuiFunction::StringDestroy);
    makeShaderEffect = profile.get<MakeShaderEffect>(HwuiFunction::ShaderCreate);
    destroyEffectResult = profile.get<DestroyEffectResult>(HwuiFunction::ShaderDestroy);
    if (!filter || !makeString || !destroyString || !makeShaderEffect || !destroyEffectResult ||
        profile.size(HwuiFunction::BloomDraw) < 16U || profile.bloomShader.empty()) {
        return InstallResult::Skipped;
    }
    stockShader = profile.bloomShader;
    depthFields = profile.bloomDepthFields;

    const int result = backend.hook(filter, reinterpret_cast<void*>(replaceDrawBloomImage),
                                    &originalDrawBloomImage);
    if (result != 0) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "Material bloom hook failed (%d)", result);
        return InstallResult::Failed;
    }
    return InstallResult::Installed;
}
