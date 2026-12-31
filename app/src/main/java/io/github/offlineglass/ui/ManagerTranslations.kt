package io.github.offlineglass.ui

import io.github.offlineglass.config.ManagerLanguage

/** Display-only translations. Native labels/IDs and target app locales remain untouched. */
internal object ManagerTranslations {
    internal val labels = mapOf(
        "适配版本：" to "Supported version: ",
        "版本与适配版本不一致，可能存在异常" to "Version mismatch. Some features may not work.",
        "好友" to "Friends",
        "主页" to "Home",
        "首页" to "Home",
        "应用" to "Apps",
        "设置" to "Settings",
        "致谢" to "Acknowledgements",
        "作者" to "Author",
        "点击查看酷安主页。" to "Tap to view the Coolapk profile.",
        "感谢提供顶栏布局创意。" to "Thanks for the top bar layout idea.",
        "离线与隐私" to "Offline and private",
        "隐藏 API 访问兼容层（6.1）" to "Hidden API access compatibility (6.1)",
        "BOM 2026.06.01；Activity Compose 1.13.0、Animation、Foundation、Material Icons Extended、Material 3 1.5.0-alpha24、UI 与 Tooling Preview" to "BOM 2026.06.01; Activity Compose 1.13.0, Animation, Foundation, Material Icons Extended, Material 3 1.5.0-alpha24, UI and Tooling Preview",
        "Navigation 3 Runtime 1.1.4 与 NavigationEvent Compose 1.1.2" to "Navigation 3 Runtime 1.1.4 and NavigationEvent Compose 1.1.2",
        "返回上一页" to "Back",
        "搜索应用或包名" to "Search apps or package names",
        "开启" to "On",
        "关闭" to "Off",
        "消息" to "Messages",
        "联系人" to "Contacts",
        "动态" to "Feed",
        "首页信息流上滑时收起底栏和独立按键；下滑或点按收起的底栏可展开。" to "Swipe up in the home feed to collapse the bar and any separate button. Swipe down or tap the collapsed bar to expand it.",
        "恢复默认" to "Reset",
        "感谢开发并开源 Glasmio。" to "Thanks for developing and open-sourcing Glasmio.",
        "取消" to "Cancel",
        "确认" to "Confirm",
        "跟随系统" to "System",
        "仅显示图标" to "Icons only",
        "模糊半径" to "Blur radius",
        "底栏高度" to "Bottom bar height",
        "短剧" to "Short dramas",
        "请授予 Root 权限" to "Root permission required",
        "Root 授权提醒" to "Root permission",
        "检测中…" to "Checking…",
        "稍后" to "Later",
        "重新检测" to "Check again",
        "隐藏产品" to "Hide products",
        "隐藏商城" to "Hide store",
        "论坛" to "Forum",
        "官方" to "Official",
        "活动" to "Events",
        "我的" to "Profile",
        "关注" to "Following",
        "发现" to "Discover",
        "发布" to "Post",
        "会员购" to "Store",
        "智能" to "Smart",
        "产品" to "Products",
        "商城" to "Store",
        "运动" to "Exercise",
        "健康" to "Health",
        "附近" to "Nearby",
        "打车" to "Ride",
        "购物券" to "Coupons",
        "搜索和探索" to "Search and Explore",
        "朋友" to "Friends",
        "我" to "Me",
        "逛" to "Explore",
        "购物车" to "Cart",
        "神券" to "Coupons",
        "订单" to "Orders",
        "推荐" to "Recommended",
        "视频" to "Videos",
        "米家" to "Mi Home",
        "设备" to "Devices",
        "游戏" to "Games",
        "榜单" to "Charts",
        "多多视频" to "Duoduo Video",
        "大促狂降价" to "Deals",
        "聊天" to "Chats",
        "个人中心" to "Profile",
        "搜索" to "Search",
        "笔记" to "Notes",
        "音乐库" to "Your Library",
        "创建" to "Create",
        "刷歌" to "Music Feed",
        "星光" to "Starlight",
        "我的淘宝" to "My Taobao",
        "微信" to "WeChat",
        "通讯录" to "Contacts",
        "收件箱" to "Inbox",
        "个人主页" to "Profile",
        "市集" to "Market",
        "闲鱼" to "Xianyu",
        "会玩" to "Explore",
        "订阅内容" to "Subscriptions",
        "通知" to "Notifications",
        "你" to "You",
        "隐藏多多视频" to "Hide Duoduo Video",
        "隐藏领券" to "Hide coupons",
        "HyperRoundCorners G2 连续圆角 · 原生材质增强" to "HyperRoundCorners G2 continuous corners · native material effects",
        "本模块 MyHyperOS 基于 LiquidTab v3.0.2（GNU GPL v3），复用其管理端 UI、第三方底栏与系统适配框架；系统 G2 连续曲率由 HyperRoundCorners 原生提供。点击查看上游项目。" to "MyHyperOS is based on LiquidTab v3.0.2 (GNU GPL v3) and reuses its manager UI, third-party bottom-bar and system-adaptation framework. G2 continuous corners are provided natively by HyperRoundCorners. Tap to view the upstream project.",
        "系统 G2 连续曲率由该独立模块原生渲染，本仓库不包含其代码。点击查看项目。" to "G2 continuous corners are rendered natively by this separate module; its code is not included in this repository. Tap to view the project.",
        "上游 LiquidTab 原作者，本项目基于其 UI 架构与管理端组件继续开发。欢迎在酷安关注原作者动态。" to "Original author of upstream LiquidTab. This project continues development on the UI architecture and manager components. Follow the author on Coolapk for updates.",
        "查看原作者 big-dictator 的 LiquidTab 开源项目（GPL-3.0）：Glasmio 连续圆角算法、桌面圆角框架、YouTube/闲鱼/美团底栏。" to "View big-dictator's open-source LiquidTab project (GPL-3.0): Glasmio continuous-corner algorithms, launcher corner framework, and YouTube/Xianyu/Meituan bottom navigation.",
        "为媒体通知启用流动氛围光效，并匹配系统当前连续圆角（超级岛保留系统原生光效，杜绝下拉小窗异常）" to "Enables flowing ambient light for media notifications and follows the system's current continuous corners (the Super Island keeps native lighting and avoids pull-down preview glitches).",
        "通知卡片圆角大小" to "Notification corner radius",
        "圆角大小" to "Corner radius",
        "重启" to "Restart",
        "创作" to "Create",
        "系统界面" to "System UI",
        "智能助理" to "App Vault",
        "当前系统的控制中心资源不可用。" to "Control Center resources are unavailable on this system.",
        "原生 100%" to "Native 100%",
        "原生圆角 0 px" to "Native radius 0 px",
        "亮度" to "Brightness",
        "音量" to "Volume",
        "媒体" to "Media",
        "融合设备中心" to "Device Center",
        "无线网络" to "Wi-Fi",
        "移动数据" to "Mobile data",
        "编辑" to "Edit",
        "蓝牙" to "Bluetooth",
        "手电筒" to "Flashlight",
        "位置" to "Location",
        "热点" to "Hotspot",
        "自动亮度" to "Auto brightness",
        "静音" to "Mute",
        "护眼" to "Reading mode",
        "深色模式" to "Dark mode",
        "振动" to "Vibration",
        "省电模式" to "Battery saver",
        "自动旋转" to "Auto-rotate",
        "屏幕录制" to "Screen recording",
        "小米互传" to "Mi Share",
        "HyperOS 主题破解" to "HyperOS Theme Patcher",
        "已开启 · 主题、字体与小组件校验" to "Enabled · theme, font and widget checks",
        "未开启" to "Off",
        "作用域状态" to "Scope status",
        "系统框架" to "System framework",
        "主题壁纸" to "Themes",
        "系统桌面" to "Home screen",
        "已勾选" to "Granted",
        "未勾选" to "Not granted",
        "无法读取 LSPosed 作用域状态" to "Unable to read LSPosed scope status",
        "请到 LSPosed 勾选未授权的作用域；作用域变更后需重启对应应用，系统框架需重启设备。" to "Grant the missing scopes in LSPosed. Restart the affected apps after changing scopes; a device reboot is required for System Framework.",
        "查看技术说明" to "Show technical details",
        "收起技术说明" to "Hide technical details",
        "系统框架仅在主题校验期间临时放行 DRM；主题壁纸处理购买状态、折扣角标与大图标授权；智能助理处理付费小组件；旧版系统桌面处理付费桌面组件，新版 Flutter 桌面会自动跳过。" to "System Framework bypasses DRM only during theme validation; Themes handles purchases, discount badges and large-icon rights; App Vault handles paid widgets; the legacy launcher handles paid desktop widgets, while the newer Flutter launcher is skipped automatically.",
        "此开关独立于各应用的「圆角优化」开关。" to "This switch is independent of each app's corner-radius optimization switch.",
    )
    internal val patterns = managerTranslationPatterns(
        "{0} 的头像" to "{0}'s avatar",
        "{0}（暂不可用）" to "{0} (unavailable)",
    )

    fun translate(text: String, language: ManagerLanguage): String = when (language) {
        ManagerLanguage.CHINESE -> text
        ManagerLanguage.ENGLISH -> translate(text, labels, patterns)
        ManagerLanguage.GERMAN -> translate(text, ManagerGerman.labels, ManagerGerman.patterns)
        ManagerLanguage.FRENCH -> translate(text, ManagerFrench.labels, ManagerFrench.patterns)
        ManagerLanguage.RUSSIAN -> translate(text, ManagerRussian.labels, ManagerRussian.patterns)
        ManagerLanguage.PORTUGUESE -> translate(text, ManagerPortuguese.labels, ManagerPortuguese.patterns)
    }

    private fun translate(
        text: String,
        labels: Map<String, String>,
        patterns: List<Pair<Regex, String>>,
    ): String {
        labels[text]?.let { return it }
        if (text.none { it in '\u4e00'..'\u9fff' }) return text
        for ((pattern, translated) in patterns) {
            val match = pattern.matchEntire(text) ?: continue
            return translated.replace("{0}", match.groupValues[1])
        }
        return text // App names, package names, technical identifiers and user content stay original.
    }
}

internal fun managerTranslationPatterns(vararg templates: Pair<String, String>): List<Pair<Regex, String>> =
    templates.map { (source, translated) ->
        val expression = source.split("{0}").joinToString("(.*?)", transform = Regex::escape)
        Regex("^$expression$", RegexOption.DOT_MATCHES_ALL) to translated
    }
