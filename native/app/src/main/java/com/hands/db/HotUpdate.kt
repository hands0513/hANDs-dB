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
        val announcements: List<Announce> = emptyList(),
        /** Per-segment versions (templates/effects/announcements/ui...):
         *  each hot segment versions independently of hotVersion. */
        val segments: Map<String, Int> = emptyMap(),
        /** UI config scalars (defaults/copy/switches) hot-delivered;
         *  applied as defaults only, never overrides user prefs. */
        val ui: Map<String, String> = emptyMap(),
        /** Integrity checksum over key fields (see checksumOf). */
        val checksum: String = ""
    )

    /** One hot effect: kind=builtin reuses a built-in renderer id with
     *  params; kind=shader carries AGSL text (precompile-checked, canvas
     *  fallback = builtinId) so new effects ship by manifest only. */
    data class HotEffect(
        val id: Int, val name: String, val cat: String, val kind: String,
        val builtinId: Int, val shader: String, val desc: String,
        val fitKinds: List<Int>, val lightPref: Double, val satPref: Double,
        val complexity: Double, val version: Int, val params: String = ""
    )
    data class Announce(val id: String, val title: String, val body: String,
                        val time: String, val link: String, val popup: Boolean = false)

    @Volatile var current: Manifest = Manifest()
        private set
    /** Last fetch outcome, shown in 设置→关于→更新 (拉取状态可见). */
    @Volatile var lastStatus: String = "尚未检查"
        private set
    fun uiString(k: String, def: String): String = current.ui[k]?.takeIf { it.isNotBlank() } ?: def
    fun uiInt(k: String, def: Int): Int = current.ui[k]?.toIntOrNull() ?: def
    fun uiBool(k: String, def: Boolean): Boolean = current.ui[k]?.let { it == "true" || it == "1" } ?: def
    /** Integrity checksum (not a signature: no private key ships in the app;
     *  detects mirror tampering/corruption of the fields that drive
     *  downloads and counts). Publisher computes the same formula. */
    fun checksumOf(m: Manifest): String {
        val raw = "${m.hotVersion}|${m.apkVersionCode}|${m.apkSha256}|${m.templates.size}|${m.effects.size}|${m.announcements.size}"
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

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
                    e.optInt("version", 1), e.optString("params")))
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
        val segments = mutableMapOf<String, Int>()
        o.optJSONObject("segments")?.let { g -> g.keys().forEach { k -> segments[k] = g.optInt(k, 0) } }
        val ui = mutableMapOf<String, String>()
        o.optJSONObject("ui")?.let { g -> g.keys().forEach { k ->
            val v = g.opt(k); if (v is String || v is Number || v is Boolean) ui[k] = v.toString() } }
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
            announcements = announcements,
            segments = segments,
            ui = ui,
            checksum = o.optString("checksum")
        )
    } catch (e: Exception) { null }

    /** Load the cached manifest (applied instantly, offline-safe). */
    fun loadCached(ctx: Context) {
        val json = ctx.getSharedPreferences("hotupdate", Context.MODE_PRIVATE)
            .getString("manifest", null) ?: return
        parse(json)?.let { current = it }
    }

    private data class Fetch(val url: String, val json: String?, val ms: Long, val etag: String?, val err: String)

    /** One mirror fetch with ETag revalidation (增量缓存: 304 = 本地清单仍新). */
    private fun fetchMirror(ctx: Context, url: String): Fetch {
        val sp = ctx.getSharedPreferences("hotupdate", Context.MODE_PRIVATE)
        val t0 = System.currentTimeMillis()
        return try {
            val c = java.net.URL(url + "?t=" + t0 / 1000).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 6000; c.useCaches = false
            c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB")
            c.setRequestProperty("Cache-Control", "no-cache")
            sp.getString("etag:$url", null)?.let { c.setRequestProperty("If-None-Match", it) }
            when (c.responseCode) {
                304 -> Fetch(url, null, System.currentTimeMillis() - t0, sp.getString("etag:$url", null), "304")
                in 200..299 -> Fetch(url, c.inputStream.bufferedReader().readText(),
                    System.currentTimeMillis() - t0, c.getHeaderField("ETag"), "")
                else -> Fetch(url, null, System.currentTimeMillis() - t0, null, "HTTP " + c.responseCode)
            }
        } catch (e: Exception) {
            Fetch(url, null, System.currentTimeMillis() - t0, null, e.javaClass.simpleName)
        }
    }

    /**
     * Fetch the newest manifest (热更新优化):
     *  - mirrors fetched in PARALLEL, highest hotVersion wins, fastest breaks ties
     *  - mirror health (latency EMA) persisted; healthy mirrors listed first,
     *    community backend ALWAYS last (尽量不走社区, 只作兜底)
     *  - ETag revalidation + cached manifest (增量/离线可用)
     *  - all-fail => one retry round after backoff on the two best mirrors
     *  - checksum verified when present; bad mirror rejected, never applied
     *  - outcome in [lastStatus] for the settings UI
     * Call off the UI thread.
     */
    fun check(ctx: Context, force: Boolean = false): String {
        val sp = ctx.getSharedPreferences("hotupdate", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - sp.getLong("lastCheck", 0L) < 6 * 3600_000L) {
            lastStatus = "更新 v${current.hotVersion}（6 小时内已查）"; return lastStatus
        }
        val community = MANIFEST_URLS.last()
        val ordered = MANIFEST_URLS.dropLast(1)
            .sortedBy { sp.getLong("health:$it", 3000L) } + community
        fun round(urls: List<String>): List<Fetch> {
            val out = java.util.Collections.synchronizedList(mutableListOf<Fetch>())
            val threads = urls.map { u -> Thread { out.add(fetchMirror(ctx, u)) }.apply { start() } }
            threads.forEach { it.join(9000) }
            return out
        }
        var fetches = round(ordered)
        fun valid(f: Fetch): Manifest? {
            val json = f.json ?: return null
            val m = parse(json) ?: return null
            if (m.hotVersion <= 0) return null
            if (m.checksum.isNotBlank() && m.checksum != checksumOf(m)) return null
            return m
        }
        if (fetches.none { valid(it) != null || it.err == "304" }) {
            Thread.sleep(900) // backoff, then retry the two healthiest mirrors
            fetches = fetches + round(ordered.take(2))
        }
        // persist mirror health (EMA) + etags
        val ed = sp.edit()
        fetches.forEach { f ->
            if (f.json != null || f.err == "304") {
                val old = sp.getLong("health:${f.url}", 3000L)
                ed.putLong("health:${f.url}", (old * 0.6 + f.ms * 0.4).toLong())
                f.etag?.let { ed.putString("etag:${f.url}", it) }
            } else ed.putLong("health:${f.url}", 12000L)
        }
        ed.apply()
        val candidates = fetches.mapNotNull { f -> valid(f)?.let { Triple(it, f.json!!, f) } }
        val best = candidates.maxWithOrNull(
            compareBy<Triple<Manifest, String, Fetch>> { it.first.hotVersion }.thenBy { -it.third.ms })
        if (best == null) {
            if (fetches.any { it.err == "304" } && current.hotVersion > 0) {
                sp.edit().putLong("lastCheck", now).apply()
                lastStatus = "已是最新更新 v${current.hotVersion}（清单未变化）"; return lastStatus
            }
            val err = fetches.lastOrNull { it.err.isNotBlank() }?.err ?: "无响应"
            lastStatus = "更新检查失败（网络 $err），当前更新 v${current.hotVersion}，稍后再试"
            return lastStatus
        }
        val (m, bestJson, fetch) = best
        sp.edit().putLong("lastCheck", now).apply()
        val isNew = m.hotVersion > current.hotVersion
        if (isNew || (force && m.hotVersion == current.hotVersion)) {
            current = m
            sp.edit().putString("manifest", bestJson).apply()
        }
        val mirrorName = when {
            fetch.url.contains("github.io") -> "Pages"
            fetch.url.contains("jsdelivr") -> "jsDelivr"
            fetch.url.contains("raw.githubusercontent") -> "raw"
            else -> "社区兜底"
        }
        val seg = if (m.segments.isEmpty()) "" else
            " · 分段 " + m.segments.entries.joinToString("/") { "${it.key}v${it.value}" }
        val apkNew = m.apkVersionCode > currentVersionCode(ctx) && m.apkUrl.isNotEmpty()
        lastStatus = (when {
            apkNew -> "有新版 ${m.apkVersionName} 可下载安装"
            isNew -> "更新已应用 v${m.hotVersion}，不用重装"
            else -> "已是最新更新 v${maxOf(m.hotVersion, current.hotVersion)}，安装包已是最新"
        }) + "（$mirrorName ${fetch.ms}ms$seg）"
        return lastStatus
    }
}
