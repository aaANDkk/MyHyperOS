// Glasmio G2 continuous-curvature corner generator for HyperOS HWUI.
// SPDX-License-Identifier: Apache-2.0
// Preserves HyperRoundCorners' 3-cubic (std::array<Point, 10>) contract and
// CornerBuilder caching while replacing the Kyant curve with Glasmio's
// REACH=1.52866495 G2 continuous-curvature profile.

#include "continuous_shape.h"

#include <algorithm>
#include <cmath>

namespace hyperround {
namespace {

constexpr double kReach = 1.52866495;
constexpr double kExtension = kReach - 1.0; // 0.52866495
constexpr double kCos = 0.9238795325112867; // cos(pi / 8)
constexpr double kSin = 0.3826834323650898; // sin(pi / 8)
constexpr double kCot = 2.4142135623730951; // cot(pi / 8)

constexpr std::uint8_t kMove = 0;
constexpr std::uint8_t kLine = 1;
constexpr std::uint8_t kCubic = 4;
constexpr std::uint8_t kClose = 5;

struct DoublePoint {
    double x;
    double y;
};

using Corner = std::array<DoublePoint, 10>;

// Bivariate polynomial approximations fitted directly to GlasmioCorner.kt
// (REACH = 1.52866495, strict G2 straight-edge joins, exact pi/8 and 3*pi/8
// split tangents). Evaluated in top-left normalized radius units where
// h = clamp((halfWidth - r) / (kExtension * r), 0, 1) and
// v = clamp((halfHeight - r) / (kExtension * r), 0, 1).
double evalGlasmioX3(double h, double v) {
    const double h2 = h * h;
    const double v2 = v * v;
    return 0.07599237
        + 0.00119242 * h + 0.02506027 * v
        + 0.00003268 * h2 + 0.00090186 * h * v - 0.00619928 * v2
        + 0.00000099 * h2 * h - 0.00000499 * h2 * v - 0.00047485 * h * v2 + 0.00115930 * v2 * v;
}

double evalGlasmioY3(double h, double v) {
    const double h2 = h * h;
    const double v2 = v * v;
    return 0.61760214
        - 0.00061948 * h - 0.04495384 * v
        - 0.00008483 * h2 - 0.00243020 * h * v + 0.01136522 * v2
        - 0.00000267 * h2 * h + 0.00000319 * h2 * v + 0.00110743 * h * v2 - 0.00214050 * v2 * v;
}

double evalGlasmioY1(double h, double v) {
    const double h2 = h * h;
    const double v2 = v * v;
    const double v3 = v2 * v;
    const double v4 = v2 * v2;
    return 0.96522121
        - 0.00391784 * h - 0.65870661 * v
        + 0.00003237 * h2 - 0.00232198 * h * v + 2.97971797 * v2
        + 0.00007295 * h2 * h - 0.00065275 * h2 * v - 0.00037397 * h * v2 - 2.01407050 * v3
        - 0.33326334 * v4 + 0.42892549 * v4 * v;
}

double evalGlasmioL3(double h, double v) {
    const double h2 = h * h;
    const double v2 = v * v;
    return 0.26547503
        - 0.02456041 * h - 0.02155920 * v
        + 0.00564726 * h2 - 0.00187388 * h * v + 0.00437546 * v2
        - 0.00095685 * h2 * h + 0.00046985 * h2 * v + 0.00042166 * h * v2 - 0.00068125 * v2 * v;
}

class CornerBuilder {
public:
    CornerBuilder()
        : mCache{build(0.0, 0.0), build(0.0, 1.0), build(1.0, 0.0), build(1.0, 1.0)} {}

    const Corner& get(double horizontal, double vertical) const {
        if ((horizontal == 0.0 || horizontal == 1.0) && (vertical == 0.0 || vertical == 1.0)) {
            const auto index = static_cast<std::size_t>(horizontal) * 2
                + static_cast<std::size_t>(vertical);
            return mCache[index];
        }
        // Uniform scaling keeps (horizontal, vertical) invariant across animation frames.
        struct DynamicEntry {
            double horizontal = -1.0;
            double vertical = -1.0;
            uint64_t lastUse = 0;
            Corner corner{};
        };
        struct DynamicCache {
            std::array<DynamicEntry, 16> entries{};
            std::size_t lastHit = 0;
            uint64_t clock = 0;
        };
        static thread_local DynamicCache dynamic;
        auto& recent = dynamic.entries[dynamic.lastHit];
        if (recent.horizontal == horizontal && recent.vertical == vertical) {
            recent.lastUse = ++dynamic.clock;
            return recent.corner;
        }
        for (std::size_t i = 0; i < dynamic.entries.size(); ++i) {
            auto& entry = dynamic.entries[i];
            if (entry.horizontal == horizontal && entry.vertical == vertical) {
                entry.lastUse = ++dynamic.clock;
                dynamic.lastHit = i;
                return entry.corner;
            }
        }
        auto victim = std::min_element(dynamic.entries.begin(), dynamic.entries.end(),
                                       [](const auto& a, const auto& b) {
                                           return a.lastUse < b.lastUse;
                                       });
        *victim = {horizontal, vertical, ++dynamic.clock, build(horizontal, vertical)};
        dynamic.lastHit = static_cast<std::size_t>(victim - dynamic.entries.begin());
        return victim->corner;
    }

private:
    static Corner build(double horizontal, double vertical) {
        const double sx = 1.0 + kExtension * horizontal;
        const double sy = 1.0 + kExtension * vertical;

        // Top-left reference coordinates: (0, sy) -> ... -> (sx, 0).
        const double x3 = evalGlasmioX3(horizontal, vertical);
        const double y3 = evalGlasmioY3(horizontal, vertical);
        const double y2 = y3 + x3 * kCot;
        const double y1 = std::clamp(evalGlasmioY1(horizontal, vertical), y2, sy);
        const double l3 = evalGlasmioL3(horizontal, vertical);

        // Symmetric counterpart for the horizontal shoulder via (v, h) swap.
        const double x6 = evalGlasmioY3(vertical, horizontal);
        const double y6 = evalGlasmioX3(vertical, horizontal);
        const double x7 = x6 + y6 * kCot;
        const double x8 = std::clamp(evalGlasmioY1(vertical, horizontal), x7, sx);
        const double l6 = evalGlasmioL3(vertical, horizontal);

        // Convert to top-right canonical frame: corner[j] = (1 - tl[9 - j].x, tl[9 - j].y).
        const DoublePoint p3{1.0 - x6, y6};
        const DoublePoint p6{1.0 - x3, y3};
        return {{{1.0 - sx, 0.0},
                 {1.0 - x8, 0.0},
                 {1.0 - x7, 0.0},
                 p3,
                 {p3.x + l6 * kCos, p3.y + l6 * kSin},
                 {p6.x - l3 * kSin, p6.y - l3 * kCos},
                 p6,
                 {1.0, y2},
                 {1.0, y1},
                 {1.0, sy}}};
    }

    const std::array<Corner, 4> mCache;
};

const Corner& cornerFor(DoublePoint halfSize, DoublePoint radius) {
    static const CornerBuilder builder;
    const double horizontal = std::clamp((halfSize.x - radius.x) / (kExtension * radius.x), 0.0, 1.0);
    const double vertical = std::clamp((halfSize.y - radius.y) / (kExtension * radius.y), 0.0, 1.0);
    return builder.get(horizontal, vertical);
}

void writeCorner(Point* output, Point edge, DoublePoint radius, const Corner& corner,
                 bool right, bool bottom, bool reverse) {
    const double scaleX = right ? radius.x : -radius.x;
    const double scaleY = bottom ? -radius.y : radius.y;
    const double x = edge.x - scaleX;
    const double y = edge.y;
    for (std::size_t i = 0; i < corner.size(); ++i) {
        const DoublePoint point = corner[reverse ? corner.size() - 1 - i : i];
        output[i] = {
            static_cast<float>(x + point.x * scaleX),
            static_cast<float>(y + point.y * scaleY),
        };
    }
}

void writeUniformPath(const Rect& bounds, DoublePoint radius, const Corner& corner, PathData& path) {
    path.verbs = {kMove, kCubic, kCubic, kCubic, kLine, kCubic, kCubic, kCubic,
                  kLine, kCubic, kCubic, kCubic, kLine, kCubic, kCubic, kCubic, kClose};
    path.verbCount = 17;
    path.pointCount = 4 * corner.size();
    auto* out = path.points.data();
    writeCorner(out, {bounds.right, bounds.top}, radius, corner, true, false, false);
    writeCorner(out + 10, {bounds.right, bounds.bottom}, radius, corner, true, true, true);
    writeCorner(out + 20, {bounds.left, bounds.bottom}, radius, corner, false, true, false);
    writeCorner(out + 30, {bounds.left, bounds.top}, radius, corner, false, false, true);
}

} // namespace

bool buildTopLeftCorner(float halfWidth, float halfHeight, float radius, std::array<Point, 10>& points) {
    if (!std::isfinite(halfWidth) || !std::isfinite(halfHeight) || !std::isfinite(radius)) {
        return false;
    }
    const double clamped = std::min({halfWidth, halfHeight, radius});
    if (clamped <= 0.0 || (clamped == halfWidth && clamped == halfHeight)) {
        return false;
    }
    const DoublePoint radii{clamped, clamped};
    writeCorner(points.data(), {0, 0}, radii, cornerFor({halfWidth, halfHeight}, radii),
                false, false, true);
    return true;
}

bool buildContinuousPath(const Outline& outline, PathData& path) {
    path.pointCount = 0;
    path.verbCount = 0;
    const Rect bounds = outline.bounds;
    const DoublePoint halfSize{
        (static_cast<double>(bounds.right) - bounds.left) * 0.5,
        (static_cast<double>(bounds.bottom) - bounds.top) * 0.5,
    };
    if (!std::isfinite(halfSize.x) || !std::isfinite(halfSize.y)
        || halfSize.x <= 0.0 || halfSize.y <= 0.0) {
        return false;
    }

    const auto first = outline.radii.front();
    if (first.x == first.y && std::all_of(outline.radii.begin() + 1, outline.radii.end(),
            [first](Point p) { return p.x == first.x && p.y == first.y; })) {
        const double clamped = std::min({static_cast<double>(first.x), halfSize.x, halfSize.y});
        if (!std::isfinite(first.x) || clamped <= 0.0 ||
            (clamped == halfSize.x && clamped == halfSize.y)) {
            return false;
        }
        const DoublePoint radius{clamped, clamped};
        writeUniformPath(bounds, radius, cornerFor(halfSize, radius), path);
        return true;
    }

    std::array<DoublePoint, 4> radii{};
    bool anyRounded = false;
    bool fullOval = true;
    for (std::size_t i = 0; i < radii.size(); ++i) {
        const Point radius = outline.radii[i];
        if (!std::isfinite(radius.x) || !std::isfinite(radius.y)) {
            return false;
        }
        if (radius.x <= 0.0f || radius.y <= 0.0f) {
            fullOval = false;
            continue;
        }

        if (radius.x == radius.y) {
            const double clamped = std::min({static_cast<double>(radius.x), halfSize.x, halfSize.y});
            radii[i] = {clamped, clamped};
        } else {
            const double scaleX = halfSize.x / radius.x;
            const double scaleY = halfSize.y / radius.y;
            const double scale = std::min({1.0, scaleX, scaleY});
            radii[i] = {scale == scaleX ? halfSize.x : radius.x * scale,
                        scale == scaleY ? halfSize.y : radius.y * scale};
        }
        anyRounded = true;
        fullOval = fullOval && radii[i].x == halfSize.x && radii[i].y == halfSize.y;
    }
    if (!anyRounded || fullOval) {
        return false;
    }

    constexpr std::array<std::size_t, 4> clockwiseFromTopRight{1, 2, 3, 0};
    DoublePoint lastRadius{};
    const Corner* corner = nullptr;
    for (std::size_t i : clockwiseFromTopRight) {
        const DoublePoint radius = radii[i];
        const bool right = i == 1 || i == 2;
        const bool bottom = i == 2 || i == 3;
        const Point edge{right ? bounds.right : bounds.left, bottom ? bounds.bottom : bounds.top};
        path.verbs[path.verbCount++] = path.pointCount == 0 ? kMove : kLine;
        if (radius.x == 0.0 || radius.y == 0.0) {
            path.points[path.pointCount++] = edge;
            continue;
        }
        if (radius.x != lastRadius.x || radius.y != lastRadius.y) {
            corner = &cornerFor(halfSize, radius);
            lastRadius = radius;
        }
        std::fill_n(path.verbs.data() + path.verbCount, 3, kCubic);
        path.verbCount += 3;
        writeCorner(path.points.data() + path.pointCount, edge, radius, *corner,
                    right, bottom, i == 0 || i == 2);
        path.pointCount += corner->size();
    }
    path.verbs[path.verbCount++] = kClose;
    return true;
}

} // namespace hyperround
