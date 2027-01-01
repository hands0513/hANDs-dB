package com.hands.db

import android.content.Context
import android.graphics.Color
import org.json.JSONObject

/**
 * Hot update （更新）: small components update without reinstalling the APK.
 *
 * A JSON manifest is published in the GitHub repo (hotupdate.json on main)
 * and mirrored by the community server. On launch (throttled) and on manual
 * check the app downloads it, caches it, and applies it in place:
 *  - extra accent color schemes （配色）
 *  - daily-challenge themes （今日挑战题库）
 *  - announcement banner text
 *  - feature flags (daily challenge / inspiration dice on-off)
 *  - big-release notice: when native code itself changes, the manifest
 *    carries the new APK version + download URL and the app prompts in-app
 *    instead of the user hunting for the installer. Native code is never
 *    hot-swapped (unsafe/unverifiable); only data/components are.
 *
 * Publishing a hot update = edit hotupdate.json in the repo, bump
 * hotVersion. Users get it next launch, no reinstall.
 */
object HotUpdate {
    // raw.githubusercontent.com is often unreachable/slow from mainland
    // networks, so try several mirrors of the same manifest in order.
    val MANIFEST_URLS = listOf(
        "https://hands0513.github.io/hANDs-dB/hotupdate.json",
        "https://cdn.jsdelivr.net/gh/hands0513/hANDs-dB@main/hotupdate.json",
        "https://raw.githubusercontent.com/hands0513/hANDs-dB/main/hotupdate.json",
        "https://hands-community.go.altare.global/api/hotupdate"
    )

    /** Real installed versionCode (never hardcode: a stale constant makes
     *  the app prompt for the version it already is, forever). */
    fun currentVersionCode(ctx: Context): Int = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
    } catch (e: Exception) { 0 }

    fun currentVersionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    data class Manifest(
        val hotVersion: Int = 0,
        val announcement: String = "",
        val notes: String = "",
        val schemes: List<ColorLib.Scheme> = emptyList(),
        val dailyThemes: List<String> = emptyList(),
        val flags: Map<String, Boolean> = emptyMap(),
        val apkVersionCode: Int = 0,
        val apkVersionName: String = "",
        val apkUrl: String = "",
        val apkNotes: String = "",
        val apkSize: Long = 0,
        val apkSha256: String = "",
        val desktopVersionName: String = "",
        val desktopUrl: String = "",
        val desktopSize: Long = 0,
        val desktopSha256: String = "",
        /** Official template-market entries (handsdb-template/1 posts). */
        val templates: List<CommunityPost> = emptyList(),
        /** Hot-delivered animation/shader effects (no reinstall needed). */
        val effects: List<HotEffect> = emptyList(),
        /** Announcement board entries, newest first. */
        val announcements: List<Announce> = emptyList()
    )

    /** One hot effect: kind=builtin reuses a built-in renderer id with
     *  params; kind=shader carries AGSL text (precompile-checked, canvas
     *  fallback = builtinId) so new effects ship by manifest only. */
    data class HotEffect(
        val id: Int, val name: String, val cat: String, val kind: String,
        val builtinId: Int, val shader: String, val desc: String,
        val fitKinds: List<Int>, val lightPref: Double, val satPref: Double,
        val complexity: Double, val version: Int
    )
    data class Announce(val id: String, val title: String, val body: String,
                        val time: String, val link: String, val popup: Boolean = false)

    @Volatile var current: Manifest = Manifest()
        private set

    fun flag(name: String, default: Boolean = true): Boolean =
        current.flags[name] ?: default

    private fun parseColor(s: String): Int? = try {
        Color.parseColor(if (s.startsWith("#")) s else "#$s")
    } catch (e: Exception) { null }

    fun parse(json: String): Manifest? = try {
        val o = JSONObject(json)
        val schemes = mutableListOf<ColorLib.Scheme>()
        o.optJSONArray("schemes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val dark = parseColor(s.optString("dark")) ?: continue
                val light = parseColor(s.optString("light")) ?: dark
                val name = s.optString("name").ifBlank { "更新配色${i + 1}" }
                schemes.add(ColorLib.Scheme(name, dark, light))
            }
        }
        val themes = mutableListOf<String>()
        o.optJSONArray("dailyThemes")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { themes.add(it) }
        }
        val flags = mutableMapOf<String, Boolean>()
        o.optJSONObject("flags")?.let { f ->
            f.keys().forEach { k -> flags[k] = f.optBoolean(k, true) }
        }
        val templates = mutableListOf<CommunityPost>()
        o.optJSONArray("templates")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let {
                templates.add(CommunityPost.fromJson(it))
            }
        }
        val effects = mutableListOf<HotEffect>()
        o.optJSONArray("effects")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val id = e.optInt("id", 0); if (id < 1000) continue
                val fit = mutableListOf<Int>()
                e.optJSONArray("fitKinds")?.let { f -> for (j in 0 until f.length()) fit.add(f.optInt(j)) }
                effects.add(HotEffect(id, e.optString("name").ifBlank { "热更新效果$id" },
                    e.optString("cat").ifBlank { "热更新" }, e.optString("kind").ifBlank { "builtin" },
                    e.optInt("builtinId", 19), e.optString("shader"), e.optString("desc"),
                    fit.ifEmpty { listOf(0,1,2,3) }, e.optDouble("lightPref", 0.5),
                    e.optDouble("satPref", 0.5), e.optDouble("complexity", 0.35),
                    e.optInt("version", 1)))
            }
        }
        val announcements = mutableListOf<Announce>()
        o.optJSONArray("announcements")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val title = a.optString("title"); if (title.isBlank()) continue
                announcements.add(Announce(a.optString("id").ifBlank { "ann$i" }, title,
                    a.optString("body"), a.optString("time"), a.optString("link"), a.optBoolean("popup")))
            }
        }
        if (announcements.isEmpty() && o.optString("announcement").isNotBlank())
            announcements.add(Announce("legacy", "公告", o.optString("announcement"), "", ""))
        val apk = o.optJSONObject("apk")
        Manifest(
            hotVersion = o.optInt("hotVersion", 0),
            announcement = o.optString("announcement"),
            notes = o.optJSONArray("notes")?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.joinToString("\n") { "· $it" } } ?: o.optString("notes"),
            schemes = schemes,
            dailyThemes = themes,
            flags = flags,
            apkVersionCode = apk?.optInt("versionCode", 0) ?: 0,
            apkVersionName = apk?.optString("versionName") ?: "",
            apkUrl = apk?.optString("url") ?: "",
            apkNotes = apk?.optString("notes") ?: "",
            apkSize = apk?.optLong("size", 0) ?: 0,
            apkSha256 = apk?.optString("sha256") ?: "",
            desktopVersionName = o.optJSONObject("desktop")?.optString("versionName") ?: "",
            desktopUrl = o.optJSONObject("desktop")?.optString("url") ?: "",
            desktopSize = o.optJSONObject("desktop")?.optLong("size", 0) ?: 0,
            desktopSha256 = o.optJSONObject("desktop")?.optString("sha256") ?: "",
            templates = templates,
            effects = effects,
            announcements = announcements
        )
    } catch (e: Exception) { null }

    /** Load the cached manifest (applied instantly, offline-safe). */
    fun loadCached(ctx: Context) {
        val json = ctx.getSharedPreferences("hotupdate", Context.MODE_PRIVATE)
            .getString("manifest", null) ?: return
        parse(json)?.let { current = it }
    }

    /**
     * Fetch the newest manifest. Returns a human status line; updates
     * [current] + cache only when hotVersion actually increases (or forced).
     * Call off the UI thread.
     */
    fun check(ctx: Context, force: Boolean = false): String {
        val sp = ctx.getSharedPreferences("hotupdate", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - sp.getLong("lastCheck", 0L) < 6 * 3600_000L)
            return "更新 v${current.hotVersion}（6 小时内已查）"
        var best: Manifest? = null
        var bestJson: String? = null
        var lastErr = ""
        for (url in MANIFEST_URLS) {
            try {
                val json = httpTextNoCache(url + "?t=" + now / 1000, 8000)
                val m = parse(json)
                // A mirror answering health JSON / stale data must not count
                // as success: only a real manifest (hotVersion > 0) does.
                if (m == null || m.hotVersion <= 0) { lastErr = "清单无效"; continue }
                if (best == null || m.hotVersion > best!!.hotVersion) { best = m; bestJson = json }
                // Try ALL mirrors: CDN-lagged mirror may serve older hotVersion;
                // keep the highest seen.
            } catch (e: Exception) { lastErr = e.javaClass.simpleName }
        }
        val m = best ?: return "更新检查失败（网络 $lastErr），当前更新 v${current.hotVersion}，稍后再试"
        sp.edit().putLong("lastCheck", now).apply()
        val isNew = m.hotVersion > current.hotVersion
        // Never downgrade: a stale mirror must not overwrite a newer cache.
        if (isNew || (force && m.hotVersion == current.hotVersion)) {
            current = m
            sp.edit().putString("manifest", bestJson).apply()
        }
        val apkNew = m.apkVersionCode > currentVersionCode(ctx) && m.apkUrl.isNotEmpty()
        return when {
            apkNew -> "有新版 ${m.apkVersionName} 可下载安装"
            isNew -> "更新已应用 v${m.hotVersion}，不用重装"
            m.hotVersion >= current.hotVersion -> "已是最新更新 v${m.hotVersion}，安装包已是最新"
            else -> "已是最新更新 v${current.hotVersion}，安装包已是最新"
        }
    }
}
