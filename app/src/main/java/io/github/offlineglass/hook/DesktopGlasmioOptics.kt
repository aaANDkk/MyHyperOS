package io.github.offlineglass.hook

/**
 * Glasmio 0.1.6 regular G2 SDF helpers retained for SystemUI shader compilation.
 */
internal const val DESKTOP_GLASMIO_OPTICS = """
float3 desktopG2(float2 point, float2 halfSize, float2 radii, float strength) {
    float2 gap = halfSize - abs(point);
    float2 signs = float2(point.x < 0.0 ? -1.0 : 1.0, point.y < 0.0 ? -1.0 : 1.0);
    float3 side = gap.x < gap.y ? float3(signs.x, 0.0, -gap.x) : float3(0.0, signs.y, -gap.y);
    float reach = 1.52866495;
    radii = min(radii, halfSize);
    if (min(radii.x, radii.y) < 0.0001 ||
        gap.x >= reach * radii.x || gap.y >= reach * radii.y) return side;
    float2 xy = gap / radii;
    float2 span = min(halfSize / radii, float2(reach));
    float3 circular = side;
    if (strength < 1.0) {
        float2 q = max(1.0 - xy, 0.0);
        float n = length(q);
        if (n > 0.00001) {
            float2 v = (q / n) / radii;
            circular = float3(signs * v, n - 1.0) / max(length(v), 0.000001);
        }
        if (strength <= 0.0) return circular;
    }
    if (strength > 1.0) {
        float2 w = clamp(1.0 - xy / span, 0.0, 1.0);
        float shoulder = w.x * w.y;
        xy *= 1.0 + 1.3 * (strength - 1.0) * shoulder * shoulder;
    }
    float2 curvature = clamp(2.89155704 * (1.0 - span / reach), 0.0, 1.0);
    float base = mix(reach, 1.0, max(curvature.x, curvature.y));
    float2 z = max(1.0 - xy / reach, 0.0);
    float t = min(z.x,z.y) / max(max(z.x,z.y), 0.000001);
    float d = length(z);
    float poly = ((((-0.926054*t + 3.15601)*t - 3.64122)*t + 1.26803)*t + 0.268531)*t*t;
    float raw = d + 1.0 - 1.0 / (1.0 - poly * clamp(d,0.0,1.0));
    float alternate = 1.0 + (length(max(1.0 - xy,0.0)) - 1.0) / reach;
    float weight = clamp((z.y > z.x ? 1.0 : -1.0) * (t - 1.0) + 0.5, 0.0, 1.0);
    float2 endWeight = smoothstep(float2(0.0), float2(1.0),
        1.0 - (span - xy) / max(reach - span, 0.000001));
    float2 tangent = mix(curvature, float2(1.0), endWeight);
    float corrected = mix(raw, alternate, mix(tangent.x, tangent.y, weight));
    float sd = min(base - min(xy.x,xy.y), 0.0) + reach * (corrected - 1.0);
    float2 normal = max(base - xy, 0.0);
    float norm = length(normal);
    if (norm <= 0.000001) return side;
    normal = signs * (normal / norm) / radii;
    float3 field = float3(normal,sd) / max(length(normal),0.000001);
    if (strength >= 1.0) return field;
    float3 blended = mix(circular,field,strength);
    return blended / max(length(blended.xy),0.000001);
}

float glasmioDisplacement(float sd, float sizeDp, bool outer) {
    float height = outer ? max(16.0, sizeDp * 0.2) : min(sizeDp * 0.25, 20.0);
    float amplitude = outer ? max(16.0, sizeDp * 0.25) : -min(sizeDp * 0.5, 60.0);
    float u = clamp(-sd / max(height, 0.0001), 0.0, 1.0);
    return amplitude * (1.0 - sqrt(u * (2.0 - u)));
}

float glasmioFrost(float distanceDp, float sizeDp) {
    float progress = clamp((sizeDp - 64.0) / 96.0, 0.0, 1.0);
    float start = -0.5 * sizeDp;
    float t = clamp((distanceDp - start) / max(-1.0 - start, 0.0001), 0.0, 1.0);
    float opacity = distanceDp < -1.0 ? mix(0.8, 0.4, t) * progress
        : distanceDp < 0.0 ? mix(0.4 * progress, 0.5, distanceDp + 1.0) : 1.0;
    return 5.0 * opacity;
}

float glasmioOuterWeight(float sd) {
    return 0.6 * clamp(sd + 1.0, 0.0, 1.0);
}

float glasmioAdaptiveDark(float4 probes) {
    if (probes.a <= 0.00001) return 0.5;
    float luma = dot(probes.rgb, float3(0.2126, 0.7152, 0.0722)) / probes.a;
    return 1.0 - smoothstep(0.2, 0.5, luma);
}

float4 glasmioMenuFrost(float4 inner, float4 fill, float darkWeight, float diffusion) {
    float3 c = inner.rgb / max(inner.a, 0.00001);
    float3 f = fill.rgb / max(fill.a, 0.00001);
    float strength = 0.9 * (0.75 + 0.25 * min(2.0 * diffusion, 1.0)) * fill.a;
    float3 blended = mix(c, mix(max(c, f), min(c, f), darkWeight), strength);
    return mix(float4(blended * inner.a, inner.a), fill, diffusion);
}

float3 glasmioFace(float3 color, float sizeDp, float darkWeight, float diffusion) {
    float3 coefficients = float3(0.2126, 0.7152, 0.0722);
    float luma = dot(color, coefficients);
    float lower = min(2.0 * diffusion, 1.0);
    float upper = max(2.0 * diffusion - 1.0, 0.0);
    float3 day = float3(luma * 0.63 + 0.4) + (color - luma) * 1.2;
    day = mix(day, float3(1.0), 0.2 * lower + 0.3 * upper);
    if (darkWeight <= 0.0) return day;
    float clearRollOff = 0.4 + 0.15 * clamp((sizeDp - 64.0) / 40.0, 0.0, 1.0);
    float rollOff = mix(clearRollOff, sizeDp > 128.0 ? 0.65 : 0.4, lower);
    float gain = clamp(1.0 - luma * rollOff, 0.0, 1.0);
    float3 night = mix(float3(luma * gain), color * gain, 1.0 + 0.3 * (1.0 - gain));
    luma = dot(night, coefficients);
    night = float3(luma + 0.125) + (night - luma) * 1.3;
    night = mix(night, float3(0.125), 0.5 * upper);
    return mix(day, night, darkWeight);
}

float desktopCoverage(float sd, float pixel) {
    float x = -sd / max(pixel, 0.0001) - 1.0;
    float tail = max(1.5 - abs(x), 0.0);
    if (x <= -0.5) return tail * tail * tail * (1.0 / 6.0);
    if (x >= 0.5) return 1.0 - tail * tail * tail * (1.0 / 6.0);
    return 0.5 + x * (0.75 - x * x / 3.0);
}

float2 desktopInk(float sd, float pixel, float width) {
    if (sd <= -width - 2.5 * pixel) return float2(1.0, 0.0);
    float cover = desktopCoverage(sd, pixel);
    float inset = desktopCoverage(sd + width, pixel);
    return float2(cover, clamp((cover - inset) / max(cover, 0.00001), 0.0, 1.0));
}

float3 glasmioRim(float3 color, float strip, float normalX, float darkWeight) {
    if (strip <= 0.0) return color;
    float threshold = mix(-0.27563736, 0.25881905, darkWeight);
    float key = clamp((normalX - threshold) / (1.0 - threshold), 0.0, 1.0);
    float fill = clamp((-normalX - threshold) / (1.0 - threshold), 0.0, 1.0);
    float bias = key / (1.5 - 0.5 * key) + fill / (1.5 - 0.5 * fill);
    float3 lit = color * (1.0 - 0.3 * bias * (3.0 - 2.0 * color));
    lit = mix(lit, float3(1.0), (1.0 - normalX * normalX) * 0.45);
    return mix(color, lit, strip);
}
"""
