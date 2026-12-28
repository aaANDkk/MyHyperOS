# MyHyperOS

**MyHyperOS** 是基于 [big-dictator/LiquidTab](https://github.com/big-dictator/LiquidTab)（`v3.0.2`，GNU GPL v3）精简提取的 LSPosed 模块：

- **只保留 Glasmio 连续曲率圆角（完美圆角）**：去除所有第三方应用适配、液态玻璃折射与自定义模糊，完整保留小米 HyperOS 系统原生材质。
- **仅作用于 HyperOS 系统模块**：
  - **系统界面**（`com.android.systemui`）：通控中心、通知卡片、侧边音量条、锁屏卡片、超级岛连续圆角
  - **系统桌面**（`com.miui.home`）：Dock、大文件夹、小组件、长按菜单连续圆角（Native 渲染层裁剪，原生材质）
  - **智能助理**（`com.miui.personalassistant`）：负一屏小组件连续圆角
  - **手机管家 / 安全助手**（`com.miui.securitycenter`）：小窗侧边栏连续圆角

## 致谢上游与原作者

本项目派生自 **[LiquidTab](https://github.com/big-dictator/LiquidTab)**，完整保留原作者 **bigdictator** 信息与上游开源致谢：

- **[big-dictator / LiquidTab](https://github.com/big-dictator/LiquidTab)**（GNU GPL v3）：Glasmio 连续圆角系统界面/桌面实现与管理端 UI 架构
- **[NEORUAA / Glasmio](https://github.com/NEORUAA/Glasmio)**：连续曲率圆角 SDF 曲线与控件
- **[kyant0 / AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)**（Apache-2.0）：开源控件与参考实现
- **Miuix KMP**、**AndroidX Jetpack Compose**、**AndroidX Graphics Shapes**、**LSPosed / HiddenApiBypass**

## 自动构建

通过 GitHub Actions（`.github/workflows/build-release.yml`）自动编译 ARM64 Native `.so` 与 Release APK，并发布至 Releases。

## 许可证

遵循上游项目许可证 **[GNU GPL v3](LICENSE)**，第三方依赖许可见 [NOTICE.md](NOTICE.md)。
