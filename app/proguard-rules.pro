-repackageclasses 'io.github.aaandkk.myhyperos.r8'
-allowaccessmodification
-dontwarn io.github.libxposed.annotation.**
-keepattributes *Annotation*

-keep class io.github.offlineglass.hook.HookEntry { *; }
-keep class !io.github.offlineglass.hook.adapters.systemui.**,!io.github.offlineglass.hook.adapters.bilibili_island.**,io.github.offlineglass.hook.** { *; }
-keep class io.github.offlineglass.config.SettingsProvider { *; }
-keep class io.github.offlineglass.config.ConfigRequestReceiver { *; }
-keep class io.github.offlineglass.hook.ModernHookEntry { public <init>(); *; }
-keep class io.github.offlineglass.hook.applockr.** { *; }

# Keep merged HyperModifier libxposed hook callbacks & runtime classes intact under R8
-keep class com.aritxonly.myhypermodifier.** { *; }
-keep class com.aritxonly.deadliner.** { *; }
-keep class top.yukonga.miuix.kmp.glass.** { *; }
