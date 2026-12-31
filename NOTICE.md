# Third-party software notices

## Rendering attribution: Kyant0 / AndroidLiquidGlass

Special thanks to Kyant (kyant0), author of AndroidLiquidGlass (Backdrop):
https://github.com/Kyant0/AndroidLiquidGlass

LiquidTab's liquid-glass refraction implementation draws on and adapts this
project's open-source rendering work. These upstream contributions are not
claimed as original LiquidTab work. AndroidLiquidGlass is licensed under the
Apache License 2.0; the license text is included at `licenses/Apache-2.0.txt`.
Attribution does not mean that the complete upstream library is bundled, or
that all blur, highlighting, native View integration and app adaptation code
originates from this one project. Preserve upstream copyright and license
headers wherever upstream source is adapted.


LiquidTab's own source code is distributed under GNU GPL v3; see `LICENSE`.

The following direct dependencies are distributed under Apache License 2.0:

| Component | Use | License |
|---|---|---|
| AndroidX Activity Compose and Jetpack Compose (Animation, Foundation, Material, Material 3, UI, Tooling Preview) | Module UI and animation | Apache-2.0 |
| AndroidX Navigation 3 Runtime/UI and Navigation Event Compose | Module secondary-page navigation | Apache-2.0 |
| AndroidX Graphics Shapes | Smoothed corner geometry | Apache-2.0 |
| Miuix Compose UI, Icons, Preference, Blur, Squircle and Navigation 3 | MIUIX-style module UI and shared effects | Apache-2.0 |
| LSPosed AndroidHiddenApiBypass 6.1 | Access to Android hidden APIs where required | Apache-2.0 |

The Apache License 2.0 text is included at `licenses/Apache-2.0.txt`.

The native View lens bridge in `rendering/KyantLensShader.kt` includes an
adaptation of Kyant0/AndroidLiquidGlass's rounded-rectangle refraction shader,
Copyright 2025 Kyant, Apache-2.0. Upstream:
https://github.com/Kyant0/AndroidLiquidGlass (backdrop/internal/Shaders.kt).
The adaptation exposes the shader to Android RenderEffect instead of Compose.

The Xposed declarations in `xposed-stubs/` are minimal compile-time API
signatures and are excluded from the APK. The module relies on the runtime
provided by the user's LSPosed installation; LSPosed itself is not bundled.

The optional iOS-style manager controls in `ui/ios/` adapt the upstream
catalog LiquidToggle, LiquidSlider and DampedDragAnimation (Kyant,
Apache-2.0). They retain the upstream drag/press animation and control geometry,
with a Miuix Backdrop bridge, Android monotonic timing, current-state callbacks,
accessibility semantics and cancellation handling. Continuous card outlines
reuse LiquidTab's shared bottom-bar shape. Preserve the source headers.

`ui/RootPermissionNotice.kt` adapts the Backdrop Catalog `DialogContent.kt`
from https://github.com/Kyant0/AndroidLiquidGlass (Kyant, Apache-2.0).
Its glass material, lens parameters and capsule-button layout are bridged to
Miuix Backdrop; LiquidTab adds bounded background Root checks and a same-window
modal overlay. Preserve its attribution when modifying or redistributing it.

Dependency versions are declared in `app/build.gradle.kts`. Their upstream
license texts and notices remain authoritative. Apart from the attributed
shader and catalog-control adaptations above, no dependency source tree or binary archive is
redistributed in this repository.

## HyperOS theme-crack hooks

The merged theme-crack behavior (system framework DRM release during
`ThemeReceiver.validateTheme`, ThemeManager purchase/large-icon hooks,
PersonalAssistant paid-widget checks and the legacy launcher checks) is adapted
from the `HyperOS主题破解` module (`com.fuck.HyperOSTheme`) and the
open-source `FuckMiuiThemeManager` project, continued as
`PersonalizeHyperTheme`:

- https://github.com/tangjin2580/FuckMiuiThemeManager
- https://github.com/tangjin2580/PersonalizeHyperTheme

Those projects are distributed under the GNU GPL v3. The module keeps its own
implementation and only reproduces the hook behavior; the original APK and its
`libdexkit.so` are not bundled.

## Glasmio

The Xiaohongshu navigation option uses [Glasmio 0.1.6](https://github.com/NEORUAA/Glasmio),
Copyright 2026 NEORUAA, under [Apache-2.0](licenses/Apache-2.0.txt).
See [upstream third-party notices](https://github.com/NEORUAA/Glasmio/blob/6a9b62003084610da966e41abafc511a29021710/THIRD_PARTY_NOTICES.md)
for its dependencies and separate symbol asset terms. Demo fonts and wallpapers are not included.

## HyperChanger third-party bottom navigation

The 15 additional third-party bottom-navigation adaptations (`btm.m.liquidglass.*`: TIM, NetEase CloudMusic, Weibo, Apple Music, Reddit, Xiaomi Store, Xiaomi Wallet, Luckin Coffee, Tencent Meeting, DouShengSheng, Instagram, X, Pinterest, GitHub, CMB Bank) are adapted from [ColdP/HyperChanger](https://github.com/ColdP/HyperChanger), Copyright 2026 btm_m, licensed under AGPL-3.0-or-later. Upstream copyright and license headers are preserved in the adapted files.

## HyperRoundCorners

System G2 continuous corners are rendered by the separate
[NEORUAA/HyperRoundCorners](https://github.com/NEORUAA/HyperRoundCorners)
LSPosed module. MyHyperOS only publishes corner-radius scaling and related
SystemUI effects; it does not bundle or redistribute HyperRoundCorners code.
See the HyperRoundCorners repository for its current installation
instructions and license terms.
