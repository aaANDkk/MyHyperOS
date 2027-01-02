package io.github.offlineglass.hook.notifyicon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.LruCache
import io.github.offlineglass.config.ModernSettingsBridge
import io.github.offlineglass.hook.compat.XposedBridge
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

internal data class AnipIconEntry(
    val packageName: String,
    val label: String,
    val color: Int,
    val defaultOverlay: Boolean,
    val zipEntryPath: String,
)

internal data class AnipSyncResult(
    val success: Boolean,
    val upToDate: Boolean = false,
    val tag: String = "",
    val count: Int = 0,
    val message: String = "",
)

/**
 * Lightweight, zero-dependency repository for ANIP (BetterAndroid/android-notification-icon-project).
 * Manager fetches & mirrors the verified ZIP via libxposed remote file; SystemUI reads it read-only,
 * keeps a single synchronized ZipFile handle for fast random access, and caches pre-sized status-bar
 * Icon objects to avoid per-notification Bitmap/Canvas allocations.
 */
internal object AnipRuleRepository {
    private const val TAG = "MyHyperOS-ANIP"
    private const val RELEASE_MANIFEST_URL =
        "https://github.com/BetterAndroid/android-notification-icon-project/releases/latest/download/anip-release.json"
    private const val RELEASE_ASSET_PREFIX =
        "https://github.com/BetterAndroid/android-notification-icon-project/releases/download/"
    private const val PROXY_1 = "https://cdn.gh-proxy.org/"
    private const val PROXY_2 = "https://ghfast.top/"
    private const val LOCAL_BUNDLE_NAME = "anip_bundle.zip"
    private const val HOST_CACHE_BUNDLE_NAME = "myhyperos_anip_bundle.zip"
    private const val AUTO_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L

    private val lock = Any()
    private val autoUpdateStarted = AtomicBoolean(false)
    @Volatile private var entriesByPackage: Map<String, AnipIconEntry> = emptyMap()
    @Volatile private var activeBundleFile: File? = null
    private var openZip: ZipFile? = null
    private val bitmapCache = LruCache<String, Bitmap>(64)
    private val statusBarIconCache = LruCache<String, Icon>(96)

    private val BUILD_VARIANT_SUFFIXES = arrayOf(
        ".dev",
        ".debug",
        ".beta",
        ".alpha",
        ".canary",
        ".nightly",
        ".preview",
        ".test",
    )

    fun allEntries(): List<AnipIconEntry> = entriesByPackage.values.toList()

    /**
     * Exact match first; if absent, strip common build-variant suffixes (e.g. `.dev`, `.debug`, `.beta`)
     * so custom/dev builds like `com.follow.clash.dev` inherit the official `com.follow.clash` ANIP rule.
     */
    fun getEntry(packageName: String): AnipIconEntry? {
        entriesByPackage[packageName]?.let { return it }
        val base = stripBuildVariantSuffix(packageName) ?: return null
        return entriesByPackage[base]
    }

    fun stripBuildVariantSuffix(packageName: String): String? {
        for (suffix in BUILD_VARIANT_SUFFIXES) {
            if (packageName.length > suffix.length + 3 && packageName.endsWith(suffix)) {
                return packageName.substring(0, packageName.length - suffix.length)
            }
        }
        return null
    }

    fun getBitmap(entry: AnipIconEntry): Bitmap? {
        bitmapCache.get(entry.zipEntryPath)?.takeIf { !it.isRecycled }?.let { return it }
        return synchronized(lock) {
            bitmapCache.get(entry.zipEntryPath)?.takeIf { !it.isRecycled }?.let { return@synchronized it }
            val zip = ensureOpenZipLocked() ?: return@synchronized null
            runCatching {
                val ze = zip.getEntry(entry.zipEntryPath) ?: return@runCatching null
                zip.getInputStream(ze).use { input ->
                    BitmapFactory.decodeStream(input)
                }
            }.getOrNull()?.also { bmp ->
                bitmapCache.put(entry.zipEntryPath, bmp)
            }
        }
    }

    /**
     * Returns a cached, status-bar-sized Icon for the ANIP rule entry.
     * Eliminates Bitmap/Canvas/Icon allocations on every repeated notification update.
     */
    fun getStatusBarIcon(entry: AnipIconEntry, context: Context, hostContext: Context? = null): Icon? {
        val targetSize = ContrastBitmapHelper.statusBarTargetSize(context, hostContext)
        val cacheKey = "${entry.zipEntryPath}@$targetSize"
        statusBarIconCache.get(cacheKey)?.let { return it }
        val raw = getBitmap(entry) ?: return null
        val scaled = ContrastBitmapHelper.scaleBitmapToStatusBar(raw, targetSize)
        val icon = Icon.createWithBitmap(scaled)
        statusBarIconCache.put(cacheKey, icon)
        return icon
    }

    private fun ensureOpenZipLocked(): ZipFile? {
        openZip?.let { return it }
        val file = activeBundleFile ?: return null
        if (!file.isFile) return null
        return runCatching { ZipFile(file) }.getOrNull()?.also { openZip = it }
    }

    private fun closeOpenZipLocked() {
        runCatching { openZip?.close() }
        openZip = null
    }

    fun localBundleFile(context: Context): File = File(context.applicationContext.filesDir, LOCAL_BUNDLE_NAME)

    fun loadFromLocal(context: Context): Int {
        val file = localBundleFile(context)
        if (!file.isFile || file.length() == 0L) return 0
        return loadBundleFile(file)
    }

    fun mirrorLocalToRemoteIfPresent(context: Context): Boolean {
        val file = localBundleFile(context)
        if (file.isFile && file.length() > 0L) {
            return ModernSettingsBridge.publishRemoteFile(NotifyIconConfig.ANIP_REMOTE_FILE, file)
        }
        return false
    }

    /** Called inside com.android.systemui to read the bundle mirrored by Manager. */
    fun loadFromRemoteInHost(context: Context): Int {
        val pfd = runCatching {
            XposedBridge.framework().openRemoteFile(NotifyIconConfig.ANIP_REMOTE_FILE)
        }.getOrNull() ?: return 0
        val cacheFile = File(context.applicationContext.cacheDir, HOST_CACHE_BUNDLE_NAME)
        val tmpFile = File(context.applicationContext.cacheDir, "$HOST_CACHE_BUNDLE_NAME.tmp")
        val copied = runCatching {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val total = input.copyTo(output)
                    output.flush()
                    total
                }
            }
        }.getOrDefault(0L)
        if (copied <= 0L) {
            tmpFile.delete()
            return 0
        }
        synchronized(lock) {
            closeOpenZipLocked()
            if (cacheFile.exists()) cacheFile.delete()
            if (!tmpFile.renameTo(cacheFile)) {
                tmpFile.copyTo(cacheFile, overwrite = true)
                tmpFile.delete()
            }
        }
        return loadBundleFile(cacheFile)
    }

    private fun loadBundleFile(file: File): Int = synchronized(lock) {
        closeOpenZipLocked()
        val parsed = runCatching { parseBundle(file) }.onFailure {
            Log.w(TAG, "Failed to parse ANIP bundle ${file.name}", it)
        }.getOrNull() ?: return 0
        entriesByPackage = parsed
        activeBundleFile = file
        bitmapCache.evictAll()
        statusBarIconCache.evictAll()
        parsed.size
    }

    /**
     * Parses system/common, system/mios, app, and game manifests from the ANIP ZIP bundle.
     * Resolves `target` aliases and filters to PNG entries that exist in the archive.
     */
    private fun parseBundle(file: File): Map<String, AnipIconEntry> {
        val result = LinkedHashMap<String, AnipIconEntry>()
        val manifestOrder = listOf(
            "system/common/manifest.json" to "system/common/res/",
            "system/mios/manifest.json" to "system/mios/res/",
            "app/manifest.json" to "app/res/",
            "game/manifest.json" to "game/res/",
        )
        ZipFile(file).use { zip ->
            val zipNames = HashSet<String>(1024)
            val entriesEnum = zip.entries()
            while (entriesEnum.hasMoreElements()) {
                zipNames.add(entriesEnum.nextElement().name)
            }
            val rawDefs = LinkedHashMap<String, Pair<JSONObject, String>>()
            for ((manifestPath, resPrefix) in manifestOrder) {
                val me = zip.getEntry(manifestPath) ?: continue
                val text = zip.getInputStream(me).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(text)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val pkg = keys.next()
                    val obj = root.optJSONObject(pkg) ?: continue
                    rawDefs[pkg] = obj to resPrefix
                }
            }
            // First pass: direct entries
            for ((pkg, pair) in rawDefs) {
                val (obj, resPrefix) = pair
                if (obj.has("target")) continue
                val format = obj.optString("format", "png")
                if (format != "png") continue
                val resPath = "$resPrefix$pkg.png"
                if (resPath !in zipNames) continue
                result[pkg] = AnipIconEntry(
                    packageName = pkg,
                    label = parseLabel(obj, pkg),
                    color = parseColor(obj.optString("color", "")),
                    defaultOverlay = obj.optBoolean("overlay", false),
                    zipEntryPath = resPath,
                )
            }
            // Second pass: alias entries pointing to a target package
            for ((pkg, pair) in rawDefs) {
                val (obj, _) = pair
                val target = obj.optString("target", "")
                if (target.isEmpty()) continue
                val base = result[target] ?: continue
                val color = parseColor(obj.optString("color", "")).takeIf { it != 0 } ?: base.color
                val overlay = if (obj.has("overlay")) obj.optBoolean("overlay", base.defaultOverlay) else base.defaultOverlay
                result[pkg] = AnipIconEntry(
                    packageName = pkg,
                    label = parseLabel(obj, base.label),
                    color = color,
                    defaultOverlay = overlay,
                    zipEntryPath = base.zipEntryPath,
                )
            }
        }
        return result
    }

    private fun parseLabel(obj: JSONObject, fallback: String): String {
        val raw = obj.opt("label") ?: return fallback
        if (raw is String && raw.isNotBlank()) return raw
        if (raw is JSONObject) {
            raw.optString("zh-CN", "").takeIf { it.isNotBlank() }?.let { return it }
            raw.optString("en", "").takeIf { it.isNotBlank() }?.let { return it }
        }
        return fallback
    }

    private fun parseColor(hex: String): Int {
        if (hex.isBlank()) return 0
        return runCatching { Color.parseColor(hex.trim()) }.getOrDefault(0)
    }

    private fun resolveUrl(rawUrl: String, syncSource: Int): String = when (syncSource) {
        NotifyIconConfig.SYNC_PROXY_1 -> "$PROXY_1$rawUrl"
        NotifyIconConfig.SYNC_PROXY_2 -> "$PROXY_2$rawUrl"
        else -> rawUrl
    }

    private fun httpGetBytes(urlStr: String, timeoutMs: Int = 20_000): ByteArray {
        var current = urlStr
        repeat(5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MyHyperOS-ANIP/1.0")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: error("Redirect $code without Location")
                    current = URL(URL(current), loc).toString()
                } else if (code in 200..299) {
                    return conn.inputStream.use { it.readBytes() }
                } else {
                    error("HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        }
        error("Too many redirects")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun syncFromCloud(context: Context, syncSource: Int, force: Boolean = false): AnipSyncResult {
        val app = context.applicationContext
        val currentPrefs = NotifyIconSettingsStore.load(app)
        val localFile = localBundleFile(app)
        return runCatching {
            val manifestBytes = httpGetBytes(resolveUrl(RELEASE_MANIFEST_URL, syncSource), 15_000)
            val json = JSONObject(manifestBytes.toString(Charsets.UTF_8))
            val tag = json.optString("tag", "").trim()
            val assetName = json.optString("assetName", "").trim()
            val expectedSha = json.optString("sha256", "").trim().lowercase()
            if (tag.isEmpty() || assetName.isEmpty()) {
                return AnipSyncResult(false, message = "远端清单字段缺失")
            }
            if (!force && tag == currentPrefs.lastRuleTag && localFile.isFile && localFile.length() > 0L) {
                val count = if (entriesByPackage.isEmpty()) loadBundleFile(localFile) else entriesByPackage.size
                mirrorLocalToRemoteIfPresent(app)
                NotifyIconSettingsStore.save(
                    app,
                    currentPrefs.copy(
                        lastSyncTime = System.currentTimeMillis(),
                        lastRuleCount = count,
                    ),
                    reloadRules = false,
                )
                return AnipSyncResult(true, upToDate = true, tag = tag, count = count, message = "已是最新名单 ($tag)")
            }
            val bundleUrl = resolveUrl("$RELEASE_ASSET_PREFIX$tag/$assetName", syncSource)
            val zipBytes = httpGetBytes(bundleUrl, 30_000)
            if (expectedSha.isNotEmpty()) {
                val actualSha = sha256Hex(zipBytes)
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    return AnipSyncResult(false, message = "文件校验失败 (SHA-256 不匹配)")
                }
            }
            val tmp = File(app.filesDir, "$LOCAL_BUNDLE_NAME.tmp")
            tmp.writeBytes(zipBytes)
            val count = parseBundle(tmp).size
            if (count <= 0) {
                tmp.delete()
                return AnipSyncResult(false, message = "规则包为空或格式无效")
            }
            synchronized(lock) {
                closeOpenZipLocked()
                if (localFile.exists()) localFile.delete()
                if (!tmp.renameTo(localFile)) {
                    tmp.copyTo(localFile, overwrite = true)
                    tmp.delete()
                }
            }
            loadBundleFile(localFile)
            ModernSettingsBridge.publishRemoteFile(NotifyIconConfig.ANIP_REMOTE_FILE, localFile)
            NotifyIconSettingsStore.save(
                app,
                currentPrefs.copy(
                    lastSyncTime = System.currentTimeMillis(),
                    lastRuleTag = tag,
                    lastRuleCount = count,
                ),
                reloadRules = true,
            )
            AnipSyncResult(true, upToDate = false, tag = tag, count = count, message = "已同步 $count 项规则 ($tag)")
        }.getOrElse { err ->
            Log.w(TAG, "ANIP sync failed", err)
            AnipSyncResult(false, message = "同步失败：${err.message ?: err.javaClass.simpleName}")
        }
    }

    /** Automatic daily background sync called when Manager launches. */
    fun maybeAutoUpdate(context: Context) {
        if (!autoUpdateStarted.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({
            runCatching {
                val prefs = NotifyIconSettingsStore.load(app)
                loadFromLocal(app)
                if (!prefs.enabled || !prefs.iconRuleFix || !prefs.autoUpdateRules) return@runCatching
                val localMissing = !localBundleFile(app).isFile || localBundleFile(app).length() == 0L
                val overdue = System.currentTimeMillis() - prefs.lastSyncTime >= AUTO_UPDATE_INTERVAL_MS
                if (localMissing || overdue) {
                    syncFromCloud(app, prefs.syncSource, force = localMissing)
                }
            }
        }, "MyHyperOS-AnipAutoSync").start()
    }
}
