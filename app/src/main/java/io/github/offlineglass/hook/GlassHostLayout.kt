package io.github.offlineglass.hook

/** Shared shader constants retained for the manager UI and rendering helpers. */
internal object GlassHostLayout {
    const val ROUNDED_RECT_SDF = """
        uniform float continuousShape;
        uniform float shapeOrientation;
        uniform float2 shapePoints[64];

        float3 continuousContour(float2 p) {
            float best = 1.0e20;
            float2 delta = float2(0.0);
            float2 winningEdge = float2(-1.0, 0.0);
            for (int i = 0; i < 64; i++) {
                float2 a = shapePoints[i];
                float2 b = shapePoints[i == 63 ? 0 : i + 1];
                float2 edge = b - a;
                float t = clamp(dot(p - a, edge) / max(dot(edge, edge), 0.0001), 0.0, 1.0);
                float2 v = p - (a + edge * t);
                float d2 = dot(v, v);
                if (d2 < best) {
                    best = d2;
                    delta = v;
                    winningEdge = edge;
                }
            }
            float2 outward = shapeOrientation * normalize(float2(winningEdge.y, -winningEdge.x));
            float distance = sqrt(best);
            float side = dot(delta, outward) >= 0.0 ? 1.0 : -1.0;
            float2 normal = distance > 0.001 ? delta * side / distance : outward;
            return float3(distance * side, normal);
        }

        float radiusAt(float2 coord, float4 radii) {
            if (coord.x >= 0.0) {
                if (coord.y <= 0.0) return radii.y;
                else return radii.z;
            } else {
                if (coord.y <= 0.0) return radii.x;
                else return radii.w;
            }
        }

        float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float outside = length(max(cornerCoord, 0.0)) - radius;
            float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
            return outside + inside;
        }

        float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                return sign(coord) * normalize(max(cornerCoord, 0.0));
            } else {
                float gradX = step(cornerCoord.y, cornerCoord.x);
                return sign(coord) * float2(gradX, 1.0 - gradX);
            }
        }
    """

    const val ROUNDED_RECT_REFRACTION_SHADER = """
        uniform shader content;
        uniform float4 safeSampleBounds;

        half4 sampleScene(float2 p) {
            if (safeSampleBounds.z > safeSampleBounds.x &&
                safeSampleBounds.w > safeSampleBounds.y) {
                p = clamp(p, safeSampleBounds.xy, safeSampleBounds.zw);
            }
            return content.eval(p);
        }

        uniform float2 size;
        uniform float2 offset;
        uniform float3 detachedGeometry;
        uniform float2 tiltBias;
        uniform float flowingLiquidEnabled;
        uniform float fullSurfaceWeight;
        uniform float unifiedDropletPilot;
        uniform float directionalRimPilot;
        uniform float monotoneFlowPilot;
        uniform float4 cornerRadii;
        uniform float refractionHeight;
        uniform float refractionAmount;
        uniform float refractionReduction;
        uniform float depthEffect;

        $ROUNDED_RECT_SDF
        ${io.github.offlineglass.rendering.FlowingLiquid.FIELD}
        ${io.github.offlineglass.rendering.LiquidMotion.RIPPLE_FIELD}

        float circleMap(float x) {
            return 1.0 - sqrt(1.0 - x * x);
        }

        half4 main(float2 coord) {
            float2 halfSize = size * 0.5;
            float2 origin = halfSize;
            if (detachedGeometry.z > 0.0) {
                if (coord.x + offset.x <= detachedGeometry.x) {
                    halfSize.x = detachedGeometry.x * 0.5;
                    origin = halfSize;
                } else {
                    halfSize.x = detachedGeometry.z;
                    origin = float2(detachedGeometry.y, halfSize.y);
                }
            }
            float2 centeredCoord = (coord + offset) - origin;
            float radius = radiusAt(centeredCoord, cornerRadii);
            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            float3 contour = float3(sd, 0.0, 0.0);
            if (continuousShape > 0.5) {
                contour = continuousContour(coord + offset);
                sd = contour.x;
            }
            float2 normalizedPosition = centeredCoord / max(halfSize, float2(1.0));
            float lensDepth = clamp(1.0 - 0.3 * dot(normalizedPosition, normalizedPosition), 0.4, 1.0);
            float2 angularShift = float2(0.0);
            if (dot(tiltBias, tiltBias) > 0.000001) {
                float3 waterNormal = normalize(float3(normalizedPosition * 0.55, 1.0));
                float3 incident = normalize(float3(tiltBias, -1.0));
                float eta = 0.75;
                float cosIncident = dot(waterNormal, incident);
                float cosFront = -waterNormal.z;
                float3 transmitted = eta * incident -
                    (eta * cosIncident + sqrt(max(1.0 - eta * eta *
                    (1.0 - cosIncident * cosIncident), 0.0))) * waterNormal;
                float3 frontRay = float3(0.0, 0.0, -eta) -
                    (eta * cosFront + sqrt(max(1.0 - eta * eta *
                    (1.0 - cosFront * cosFront), 0.0))) * waterNormal;
                angularShift = transmitted.xy / max(-transmitted.z, 0.15) -
                    frontRay.xy / max(-frontRay.z, 0.15);
            }
            float2 viewShift = angularShift * min(halfSize.x, halfSize.y) * 0.95 * lensDepth;
            if (flowingLiquidEnabled > 0.5) {
                viewShift = angularShift * min(halfSize.x, halfSize.y) * 0.25 * lensDepth +
                    flowingLiquidOffset(normalizedPosition, tiltBias, halfSize);
                viewShift += flowingReboundOffset(normalizedPosition, halfSize);
            }
            viewShift *= 1.0 - refractionReduction;
            float flowGain = flowingLiquidEnabled > 0.5 ?
                flowingRimGain(normalizedPosition, tiltBias, halfSize) : 1.0;
            if (flowingLiquidEnabled > 0.5) flowGain = flowingRippleGain(flowGain, normalizedPosition);
            float localRefractionHeight = flowingLiquidEnabled > 0.5 ?
                min(refractionHeight * (flowMotionEnabled > 0.5 ? max(sqrt(flowGain), 0.70) : sqrt(flowGain)),
                    min(halfSize.x, halfSize.y) * 0.92) :
                refractionHeight;
            float2 interiorShift = flowingInteriorRefraction(normalizedPosition,
                refractionAmount, flowGain) * fullSurfaceWeight;
            if (-sd >= localRefractionHeight) return sampleScene(coord + viewShift + interiorShift);

            sd = min(sd, 0.0);
            float lensT = clamp(1.0 - -sd / max(localRefractionHeight, 0.001), 0.0, 1.0);
            float d = (flowMotionEnabled > 0.5 ? flowingMotionCurve(lensT) : circleMap(lensT)) * refractionAmount;
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 grad = normalize(
                (continuousShape > 0.5 ? contour.yz : gradSdRoundedRect(centeredCoord, halfSize, gradRadius)) +
                depthEffect * normalize(centeredCoord));
            float2 tiltedGrad = grad + angularShift * 1.3;
            float tiltedAmount = d * (1.0 + dot(grad, tiltBias));
            if (flowingLiquidEnabled > 0.5) {
                tiltedAmount *= flowGain;
            }
            float rimWeight = smoothstep(0.0, 1.0, lensT);
            return sampleScene(coord + viewShift + tiltedAmount * tiltedGrad +
                interiorShift * (1.0 - rimWeight));
        }
    """

    val ROUNDED_RECT_DISPERSION_SHADER by lazy {
        io.github.offlineglass.rendering.PostureGlass.wrap(ROUNDED_RECT_DISPERSION_BASE, flowing = false)
    }

    private const val ROUNDED_RECT_DISPERSION_BASE = """
        uniform shader content;
        uniform float2 size;
        uniform float2 offset;
        uniform float4 cornerRadii;
        uniform float refractionHeight;
        uniform float refractionAmount;
        uniform float depthEffect;
        uniform float chromaticAberration;

        $ROUNDED_RECT_SDF

        float circleMap(float x) {
            return 1.0 - sqrt(1.0 - x * x);
        }

        half4 main(float2 coord) {
            float2 halfSize = size * 0.5;
            float2 centeredCoord = (coord + offset) - halfSize;
            float radius = radiusAt(centeredCoord, cornerRadii);
            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            float3 contour = float3(sd, 0.0, 0.0);
            if (continuousShape > 0.5) {
                contour = continuousContour(coord + offset);
                sd = contour.x;
            }
            if (-sd >= refractionHeight) return content.eval(coord);
            sd = min(sd, 0.0);
            float t = clamp(1.0 + sd / refractionHeight, 0.0, 1.0);
            float d = circleMap(t) * refractionAmount;
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 grad = normalize(
                (continuousShape > 0.5 ? contour.yz : gradSdRoundedRect(centeredCoord, halfSize, gradRadius)) +
                depthEffect * normalize(centeredCoord)
            );
            float2 refractedCoord = coord + d * grad;
            float dispersionIntensity = chromaticAberration *
                ((centeredCoord.x * centeredCoord.y) / (halfSize.x * halfSize.y));
            float2 dispersedCoord = d * grad * dispersionIntensity;

            half4 color = half4(0.0);
            half4 red = content.eval(refractedCoord + dispersedCoord);
            color.r += red.r / 3.5; color.a += red.a / 7.0;
            half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
            color.r += orange.r / 3.5; color.g += orange.g / 7.0; color.a += orange.a / 7.0;
            half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
            color.r += yellow.r / 3.5; color.g += yellow.g / 3.5; color.a += yellow.a / 7.0;
            half4 green = content.eval(refractedCoord);
            color.g += green.g / 3.5; color.a += green.a / 7.0;
            half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
            color.g += cyan.g / 3.5; color.b += cyan.b / 3.0; color.a += cyan.a / 7.0;
            half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
            color.b += blue.b / 3.0; color.a += blue.a / 7.0;
            half4 purple = content.eval(refractedCoord - dispersedCoord);
            color.r += purple.r / 7.0; color.b += purple.b / 3.0; color.a += purple.a / 7.0;
            return color;
        }
    """

    const val BLOOM_STROKE_DUAL_SHADER = """
        uniform float2 halfView;
        uniform float highlightAlpha;
        layout(color) uniform half4 strokeColor;
        uniform float strokeAlphaMul;
        uniform float featherBand;
        uniform float whiteLight;
        uniform float3 lightDir1;
        layout(color) uniform half4 lightColor1;
        uniform float lightIntensity1;
        uniform float3 lightDir2;
        layout(color) uniform half4 lightColor2;
        uniform float lightIntensity2;

        half4 main(float2 fragCoord) {
            float2 delta = fragCoord - halfView;
            float2 n = delta / max(length(delta), 0.001);
            half3 rgb = strokeColor.rgb * half(strokeAlphaMul);
            float l1 = dot(n, normalize(lightDir1.xy));
            rgb += half(l1 * l1 * lightIntensity1) * lightColor1.rgb;
            float l2 = dot(n, normalize(lightDir2.xy));
            rgb += half(l2 * l2 * lightIntensity2) * lightColor2.rgb;
            float lightEnergy = float(dot(rgb, half3(0.2126, 0.7152, 0.0722)));
            float gain = 1.0;
            float band = abs(featherBand);
            if (band > 0.5) {
                float brightness = clamp(lightEnergy * highlightAlpha / 0.75, 0.0, 1.0);
                float spread = brightness * brightness;
                float inner = 0.27 * spread;
                float middle = 0.17 * spread * brightness;
                float outer = 0.08 * spread * spread;
                if (featherBand < 0.0) {
                    inner = 0.28 * smoothstep(0.08, 0.35, brightness);
                    middle = 0.22 * smoothstep(0.20, 0.56, brightness);
                    outer = 0.16 * smoothstep(0.38, 0.80, brightness);
                }
                if (band < 1.5) gain = 1.0 - inner - middle - outer;
                else if (band < 2.5) gain = inner;
                else if (band < 3.5) gain = middle;
                else gain = outer;
            }
            half a = half(highlightAlpha * gain);
            half whiteAlpha = half(clamp(float(a) * lightEnergy, 0.0, 1.0));
            return whiteLight > 0.5 ? half4(whiteAlpha) : half4(rgb * a, a);
        }
    """
}
