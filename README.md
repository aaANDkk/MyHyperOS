# MyHyperOS

**MyHyperOS** 是基于 [big-dictator/LiquidTab](https://github.com/big-dictator/LiquidTab)（`v3.0.2`，GNU GPL v3）精简提取的 LSPosed 模块：

- **只保留 Glasmio 连续曲率圆角（完美圆角）**：去除所有第三方应用适配、液态玻璃折射与自定义模糊，完整保留小米 HyperOS 系统原生材质。
- **仅作用于 HyperOS 系统模块**：
  - **系统界面**（`com.android.systemui`）：通控中心、通知卡片、侧边音量条、锁屏卡片、超级岛连续圆角
  - **智能助理**（`com.miui.personalassistant`）：负一屏小组件连续圆角
  - **手机管家 / 安全助手**（`com.miui.securitycenter`）：小窗侧边栏连续圆角

## 主题破解

「系统框架」页面内新增 **HyperOS 主题破解** 开关（默认开启，与原版 APK 一致）。该开关与各应用的「启用…圆角优化」开关**完全独立**：
关闭任意应用的圆角优化，都不会关闭主题破解。

主题破解会同时 hook **4 个应用**，请在 LSPosed 中确认以下作用域全部勾选：

| 应用 | 作用域 | 作用 |
|---|---|---|
| 系统框架 | `system` / `android` | 仅在 `ThemeReceiver.validateTheme` 校验期间临时放行 `DrmManager.isLegal`，校验结束立即恢复；不同 LSPosed 版本使用不同作用域名 |
| 主题壁纸 | `com.android.thememanager` | 购买状态、折扣价角标、大图标授权文件、DRM 校验结果 |
| 智能助理 | `com.miui.personalassistant` | 付费小组件 / MAML 的购买与下载判断 |
| 系统桌面 | `com.miui.home` | 旧版 Java 桌面的付费小组件判断；新版 Flutter 桌面无对应 Java 类时自动跳过 |

> 系统框架首次勾选后需要重启设备；新增作用域后请重启对应应用。
>
> **系统框架作用域说明**：不同 LSPosed 版本把 system_server 显示为 `system` 或 `android`，
> 本模块同时声明了这两个作用域名；请勾选 LSPosed 中实际显示的那个，若两个都显示建议都勾选。
>
> **系统桌面说明**：`com.miui.home` 8.01.03.339 是 `hasCode=false` 的 Flutter 桌面，APK 内没有
> `classes.dex`，也不存在旧版的 `com.miui.maml.widget.edit.MamlutilKt` /
> `com.miui.home.launcher.gadget.MaMlPendingHostView` 类。本模块已移除桌面圆角/玻璃 hook，
> 桌面只保留主题破解中的付费小组件 hook；在新版桌面上该旧类会安全跳过。

## 致谢上游与原作者

本项目派生自 **[LiquidTab](https://github.com/big-dictator/LiquidTab)**，完整保留原作者 **bigdictator** 信息与上游开源致谢：

- **[big-dictator / LiquidTab](https://github.com/big-dictator/LiquidTab)**（GNU GPL v3）：Glasmio 连续圆角系统界面实现与管理端 UI 架构
- **[NEORUAA / Glasmio](https://github.com/NEORUAA/Glasmio)**：连续曲率圆角 SDF 曲线与控件
- **[kyant0 / AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)**（Apache-2.0）：开源控件与参考实现
- **Miuix KMP**、**AndroidX Jetpack Compose**、**AndroidX Graphics Shapes**、**LSPosed / HiddenApiBypass**

## 自动构建

通过 GitHub Actions（`.github/workflows/build-release.yml`）自动编译 Release APK，并发布至 Releases。

## 许可证

遵循上游项目许可证 **[GNU GPL v3](LICENSE)**，第三方依赖许可见 [NOTICE.md](NOTICE.md)。
