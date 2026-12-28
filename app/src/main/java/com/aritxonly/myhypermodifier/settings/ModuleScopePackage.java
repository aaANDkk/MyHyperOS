package com.aritxonly.myhypermodifier;

import java.util.Set;

/** Package constants for merged HyperModifier bottom-bar and SystemUI hooks. */
public final class ModuleScopePackage {
    public static final String SYSTEM_UI = "com.android.systemui";
    public static final String PLUGIN = "miui.systemui.plugin";
    public static final String XIAOMI_HEALTH = "com.mi.health";
    public static final String MI_MUSIC = "com.miui.player";
    public static final String MARKET = "com.xiaomi.market";
    public static final String MI_HOME = "com.xiaomi.smarthome";
    public static final String AMAP = "com.autonavi.minimap";
    public static final String XIAOMI_COMMUNITY = "com.xiaomi.vipaccount";
    public static final String SPOTIFY = "com.spotify.music";
    public static final String NIO = "cn.com.weilaihui3";
    public static final String ALIPAY = "com.eg.android.AlipayGphone";
    public static final String DOUYIN = "com.ss.android.ugc.aweme";
    public static final String DOUYIN_LITE = "com.ss.android.ugc.aweme.lite";
    public static final String KUAISHOU = "com.smile.gifmaker";
    public static final String KUAISHOU_LITE = "com.kuaishou.nebula";
    public static final String XHS = "com.xingin.xhs";
    public static final String WECHAT = "com.tencent.mm";
    public static final String QQ = "com.tencent.mobileqq";
    public static final String QQ_MUSIC = "com.tencent.qqmusic";
    public static final String PINDUODUO = "com.xunmeng.pinduoduo";
    public static final String TAOBAO = "com.taobao.taobao";
    public static final String JINGDONG = "com.jingdong.app.mall";
    public static final String DOUYIN_MALL = "com.ss.android.ugc.livelite";
    public static final String CAINIAO = "com.cainiao.wireless";
    public static final String PILIPLUS = "com.example.piliplus";
    public static final String BILIBILI = "tv.danmaku.bili";

    public static final Set<String> PACKAGES = Set.of(
            SYSTEM_UI, PLUGIN, XIAOMI_HEALTH, MI_MUSIC, NIO,
            MARKET, MI_HOME, AMAP, XIAOMI_COMMUNITY, BILIBILI, SPOTIFY, DOUYIN, ALIPAY,
            DOUYIN_LITE, KUAISHOU, KUAISHOU_LITE, XHS, WECHAT, QQ, QQ_MUSIC,
            PINDUODUO, TAOBAO, JINGDONG, DOUYIN_MALL, CAINIAO, PILIPLUS
    );

    private ModuleScopePackage() {}
}
