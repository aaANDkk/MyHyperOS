# MyHyperOS

**MyHyperOS** 是基于 [big-dictator/LiquidTab](https://github.com/big-dictator/LiquidTab)（GNU GPL v3）、[AritxOnly/HyperModifier](https://github.com/AritxOnly/HyperModifier)（GNU GPL v3）、[ColdP/HyperChanger](https://github.com/ColdP/HyperChanger)（AGPL-3.0-or-later）、[HowieHChen/XiaomiHelper](https://github.com/HowieHChen/XiaomiHelper)（GNU GPL v3）与 [1812z/APPLock-R](https://github.com/1812z/APPLock-R) 整合优化的 HyperOS LSPosed 模块（libxposed API 102）。

> **系统圆角说明**：本模块负责系统界面圆角**半径缩放**与相关视觉功能；G2 连续曲率由独立的 [NEORUAA/HyperRoundCorners](https://github.com/NEORUAA/HyperRoundCorners) 模块原生渲染，本仓库不包含其代码。如需启用 G2 连续圆角，请另行安装并启用 HyperRoundCorners。

## 主要功能

### 1. HyperOS 系统模块美化与增强

- **系统界面（`com.android.systemui` / `miui.systemui.plugin`）**
  - 通控中心、通知卡片、侧边音量条、锁屏卡片等圆角半径缩放；G2 连续曲率由 HyperRoundCorners 提供
  - 媒体通知与超级岛氛围光效、48×48 HSV 12 色相桶优化取色
  - 通知取色统一与头部渐变模糊等原生材质增强
  - 锁屏 24 小时强制冒号、息屏时钟字重、锁屏快捷方式官方柔光玻璃、锁屏/悬浮通知底部间距
- **系统设置（`com.android.settings`）**
  - 51 枚原生 VectorDrawable 矢量图标美化（拟物风无界 / 扁平风双套风格，自动适配手机与平板）
  - 首页 Google 设置入口与 LSPosed / Vector 管理器快捷入口
- **系统框架（`system`）**
  - **APPLock-R 后台防杀**：精准拦截一键清理与上滑清理，支持白名单 / 黑名单模式
  - **HyperOS 主题破解**：独立开关控制，涵盖 `system`、`com.android.thememanager`、`com.miui.personalassistant`、`com.miui.home`

### 2. 第三方应用底部导航栏（可选）

- 整合 LiquidTab、HyperModifier 与 HyperChanger 三套互不重叠的适配引擎，均默认按需启用、未启用时不安装业务 Hook。

## 环境与前提

- HyperOS 4，LSPosed 或其他支持 libxposed API 102 的框架
- 推荐作用域见 [`app/xposed-scope.list`](app/xposed-scope.list)
- G2 连续圆角需要另行安装并启用 HyperRoundCorners；本模块仍可独立提供半径缩放、通知增强、底部间距与第三方应用适配
- 模块没有网络权限；配置与状态保存在设备本地

## 主题破解作用域说明

主题破解会同时作用于 **4 个应用**，请在 LSPosed 中确认以下作用域勾选（修改系统框架作用域后需重启设备）：

| 应用 | 作用域 | 作用 |
|---|---|---|
| 系统框架 | `system` | 仅在 `ThemeReceiver.validateTheme` 校验期间临时放行 `DrmManager.isLegal` |
| 主题壁纸 | `com.android.thememanager` | 购买状态、折扣价角标、大图标授权文件、DRM 校验结果 |
| 智能助理 | `com.miui.personalassistant` | 付费小组件 / MAML 的购买与下载判断 |
| 系统桌面 | `com.miui.home` | 旧版 Java 桌面的付费小组件判断（新版 Flutter 桌面自动安全跳过） |

## 开发与验证

```bash
python3 tools/quality_gate.py
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

质量门禁会检查源码包/目录一致性、废弃配置残留、翻译 key 对齐与源码标记；目前系统级 Hook 的性能优化已在上游对比中完成，后续应以真机性能数据和回归测试为主，而不是继续增加全局 Hook。

## 致谢上游与原作者

- **[big-dictator / LiquidTab](https://github.com/big-dictator/LiquidTab)**（GNU GPL v3）：管理端 UI 架构、第三方底栏适配、系统界面框架与 Glasmio 连续曲面算法参考
- **[AritxOnly / HyperModifier](https://github.com/AritxOnly/HyperModifier)**（GNU GPL v3）：锁屏/息屏增强、设置入口及悬浮底栏实现
- **[ColdP / HyperChanger](https://github.com/ColdP/HyperChanger)**（AGPL-3.0-or-later）：多应用底部导航栏引擎
- **[HowieHChen / XiaomiHelper](https://github.com/HowieHChen/XiaomiHelper)**（GNU GPL v3）：媒体通知/超级岛氛围光效与优化取色算法
- **[ReChronoRain / HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)**（AGPL-3.0）：系统设置 Google 入口与设备形态识别参考
- **[1812z / APPLock-R](https://github.com/1812z/APPLock-R)** & Mufanc / AppLock：后台防清理机制
- **[NEORUAA / HyperRoundCorners](https://github.com/NEORUAA/HyperRoundCorners)**：系统 G2 连续圆角的原生渲染（独立模块）
- **[NEORUAA / Glasmio](https://github.com/NEORUAA/Glasmio)**、**[kyant0 / AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)**、**Miuix KMP**、**AndroidX Jetpack Compose**、**LSPosed / HiddenApiBypass**

## 自动构建

通过 GitHub Actions（[.github/workflows/build-release.yml](.github/workflows/build-release.yml)）执行质量门禁、单元测试与 Release 编译，并发布至 GitHub Releases。

## 许可证

遵循上游项目许可证 **[GNU GPL v3](LICENSE)**，第三方依赖许可见 [NOTICE.md](NOTICE.md)。
