# MyHyperOS

**MyHyperOS** 是基于 [big-dictator/LiquidTab](https://github.com/big-dictator/LiquidTab)（GNU GPL v3）、[AritxOnly/HyperModifier](https://github.com/AritxOnly/HyperModifier)（GNU GPL v3）、[ColdP/HyperChanger](https://github.com/ColdP/HyperChanger)（AGPL-3.0-or-later）、[HowieHChen/XiaomiHelper](https://github.com/HowieHChen/XiaomiHelper)（GNU GPL v3）与 [1812z/APPLock-R](https://github.com/1812z/APPLock-R) 整合优化的 HyperOS LSPosed 模块（libxposed API 102）。

## 核心功能

### 1. HyperOS 系统模块美化与增强
- **系统界面（`com.android.systemui` / `miui.systemui.plugin`）**：
  - 通控中心、通知卡片、侧边音量条、锁屏卡片、超级岛 Glasmio G2 连续曲率圆角（保留原生材质）
  - 媒体通知与超级岛氛围光效及 48×48 HSV 12 色相桶优化取色
  - 锁屏 24 小时强制冒号、息屏时钟字重、锁屏快捷方式官方柔光玻璃、锁屏与悬浮通知底部间距
- **系统设置（`com.android.settings`）**：
  - 51 枚原生 VectorDrawable 矢量图标美化（拟物风无界 / 扁平风双套风格，自动适配手机与平板）
  - 首页解锁 Google 设置入口与 LSPosed / Vector 管理器快捷入口
- **手机管家 / 安全助手（`com.miui.securitycenter`）**：小窗侧边栏连续曲率圆角
- **融合设备中心（`com.xiaomi.smarthome` / `com.milink.service`）**：详情卡片连续曲率圆角
- **系统框架（`system`）**：
  - **APPLock-R 后台防杀**：精准拦截一键清理与上滑清理，支持白名单 / 黑名单模式
  - **HyperOS 主题破解**：独立开关控制，涵盖 `system`、`com.android.thememanager`、`com.miui.personalassistant`、`com.miui.home`

### 2. 第三方应用底部导航栏（可选）
- 整合 LiquidTab、HyperModifier 与 HyperChanger 三套互不重叠的适配引擎，均默认按需启用、未启用时不安装业务 Hook。

## 主题破解作用域说明

主题破解会同时作用于 **4 个应用**，请在 LSPosed 中确认以下作用域勾选（修改系统框架作用域后需重启设备）：

| 应用 | 作用域 | 作用 |
|---|---|---|
| 系统框架 | `system` | 仅在 `ThemeReceiver.validateTheme` 校验期间临时放行 `DrmManager.isLegal` |
| 主题壁纸 | `com.android.thememanager` | 购买状态、折扣价角标、大图标授权文件、DRM 校验结果 |
| 智能助理 | `com.miui.personalassistant` | 付费小组件 / MAML 的购买与下载判断 |
| 系统桌面 | `com.miui.home` | 旧版 Java 桌面的付费小组件判断（新版 Flutter 桌面自动安全跳过） |

## 致谢上游与原作者

- **[big-dictator / LiquidTab](https://github.com/big-dictator/LiquidTab)**（GNU GPL v3）：Glasmio 连续圆角系统界面实现与管理端 UI 架构
- **[AritxOnly / HyperModifier](https://github.com/AritxOnly/HyperModifier)**（GNU GPL v3）：锁屏/息屏增强、设置入口及悬浮底栏实现
- **[ColdP / HyperChanger](https://github.com/ColdP/HyperChanger)**（AGPL-3.0-or-later）：多应用底部导航栏引擎
- **[HowieHChen / XiaomiHelper](https://github.com/HowieHChen/XiaomiHelper)**（GNU GPL v3）：媒体通知/超级岛氛围光效与优化取色算法
- **[ReChronoRain / HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)**（AGPL-3.0）：系统设置 Google 入口与设备形态识别参考
- **[1812z / APPLock-R](https://github.com/1812z/APPLock-R)** & Mufanc / AppLock：后台防清理机制
- **[NEORUAA / Glasmio](https://github.com/NEORUAA/Glasmio)**、**[kyant0 / AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)**、**Miuix KMP**、**AndroidX Jetpack Compose**、**LSPosed / HiddenApiBypass**

## 自动构建

通过 GitHub Actions（[.github/workflows/build-release.yml](.github/workflows/build-release.yml)）自动编译 Release APK，并发布至 GitHub Releases。

## 许可证

遵循上游项目许可证 **[GNU GPL v3](LICENSE)**，第三方依赖许可见 [NOTICE.md](NOTICE.md)。
