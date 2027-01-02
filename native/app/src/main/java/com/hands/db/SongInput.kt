package com.hands.db

/**
* 歌曲单输入框识别（军团联合产出：DeepSeek/Kimi/豆包草案 + DeepSeek/Kimi
* 交叉审稿后整合）。规则按审稿裁决版：
* 0 手动锁定优先；1 恰好 1 个白名单音乐 URL 判链接；
* 2 多 URL / 非白名单 URL 不直判，含 http 绝不静默当关键词；
* 3 平台名 + 强动作词组合判口令；4 其余关键词。
* 禁止域名后缀泛匹配、长度换行判口令、单个「分享」判口令。
*/
enum class SongInputMode { KEYWORD, LINK, CODE}

data class SongInputVerdict(
val mode: SongInputMode,
val extractedUrl: String? = null,
val hasLinkHint: Boolean = false
)

object SongInputClassifier {
private val MUSIC_HOSTS = listOf(
"163cn.tv", "youtu.be", "music.163.com", "y.qq.com", "i.y.qq.com",
"open.spotify.com", "spotify.link", "music.apple.com", "youtube.com"
)
// Only two URL shapes count: explicit http(s)://..., or a bare
// whitelisted host. Bare non-whitelist domains are NOT extracted,
// so "晴天.com" / "v.2" / "abc.def" stay keywords (review fix).
private val HTTP_URL_RE = Regex("""https?://[^\s，。！？、；：""''（）《》<>]+""", RegexOption.IGNORE_CASE)
private val BARE_HOST_RE = Regex(
"""(?<![A-Za-z0-9.-])(?:[A-Za-z0-9-]+\.)*(?:163cn\.tv|youtu\.be|music\.163\.com|y\.qq\.com|i\.y\.qq\.com|open\.spotify\.com|spotify\.link|music\.apple\.com|youtube\.com)(?:/[^\s，。！？、；：""''（）《》<>]*)?""",
RegexOption.IGNORE_CASE
)
private val PLATFORMS = listOf("网易云音乐", "网易云", "QQ音乐", "酷狗音乐", "酷我音乐", "Spotify", "Apple Music", "YouTube")
private val STRONG_ACTIONS = listOf("复制打开", "复制这条", "分享口令", "打开APP", "打开App", "打开app", "复制链接打开")

private fun hostOf(url: String): String {
var s = url.trim()
s = s.substringAfter("://", s)
s = s.substringBefore('/').substringBefore('?').substringBefore('#')
s = s.substringAfter('@')
return s.substringBefore(':').lowercase()
}

private fun isMusicHost(host: String): Boolean =
MUSIC_HOSTS.any { host == it || host.endsWith(".$it")}

private fun trimUrl(u: String): String =
u.trimEnd('.', ',', ';', ':', ')', ']', '}', '!', '?', '。', '，', '；', '：', '！', '？', '、')

fun classify(raw: String, locked: SongInputMode?): SongInputVerdict {
val text = raw.trim()
if (text.isEmpty()) return SongInputVerdict(locked?: SongInputMode.KEYWORD)
val httpUrls = HTTP_URL_RE.findAll(text).map { trimUrl(it.value)}.toList()
val bareUrls = if (httpUrls.isEmpty())
BARE_HOST_RE.findAll(text).map { trimUrl(it.value)}.toList() else emptyList()
val urls = httpUrls + bareUrls
val musicUrls = urls.filter { isMusicHost(hostOf(it))}
val extracted = musicUrls.singleOrNull()
if (locked!= null) return SongInputVerdict(locked, extracted, urls.isNotEmpty())
// Rule 1: exactly one URL in total and it is whitelisted music.
if (urls.size == 1 && musicUrls.size == 1)
return SongInputVerdict(SongInputMode.LINK, musicUrls[0])
// Rule 2: multiple / non-whitelist URLs, or any http mention:
// never silently search it as a keyword; hint + chip can switch.
if (urls.isNotEmpty() || text.contains("http", ignoreCase = true))
return SongInputVerdict(SongInputMode.KEYWORD, extracted, hasLinkHint = true)
// Rule 3: platform name + strong action phrase = share code.
val hasPlatform = PLATFORMS.any { text.contains(it, ignoreCase = true)}
val hasAction = STRONG_ACTIONS.any { text.contains(it)}
if (hasPlatform && hasAction) return SongInputVerdict(SongInputMode.CODE)
// Rule 4: everything else is a keyword.
return SongInputVerdict(SongInputMode.KEYWORD)
}
}
