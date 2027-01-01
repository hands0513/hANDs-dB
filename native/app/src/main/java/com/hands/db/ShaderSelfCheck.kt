package com.hands.db

import android.graphics.RuntimeShader
import android.os.Build

/**
 * 批次B·借鉴点4：AI shader 编译实测 + 错误回喂闭环。
 *
 * 以前 aiShaderCode() 只试编译一次，抛异常就整体回退素材库，模型永远
 * 不知道自己错在哪。现在：静态白名单检查 → 真机 RuntimeShader 实编译
 * → 把带行号的编译错误原样回喂模型改 → 再编译，最多 N 轮；全失败才
 * 回退。通用闭环 [shaderRepairLoop] 与具体智谱调用 [aiShaderCodeChecked]
 * 分开，热更新/market 的 shader 也能用 [checkHotShader] 预检。
 */

data class ShaderError(val line: Int, val message: String, val raw: String = message)

data class ShaderCheck(
    val ok: Boolean,                 // lint 无 error 且（能编译时）实编译通过
    val compiled: Boolean,           // 是否真的在 RuntimeShader 上编译过
    val skippedCompile: Boolean,     // API<33 无法实编译，只做了静态检查
    val errors: List<ShaderError> = emptyList(),
    val warnings: List<String> = emptyList(),
    val declaredUniforms: List<String> = emptyList()
) {
    fun errorText(): String = errors.joinToString("\n") {
        if (it.line > 0) "line ${it.line}: ${it.message}" else it.message
    }
}

private val uniformRe = Regex(
    """uniform\s+(float|half|int|vec[234]|float[234]|half[234]|mat[234](?:x[234])?)\s+(\w+)\s*;""")
private val bannedTokens = listOf("texture", "sampler", "image(", "while", "for(",
    "import", "http", "#include", "dFdx", "dFdy")

fun declaredUniforms(src: String): List<Pair<String, String>> =
    uniformRe.findAll(src).map { it.groupValues[2] to it.groupValues[1] }.toList()

/** Pull "line N: msg" style errors out of a SkSL/AGSL compile exception.
 *  Formats vary by Android version, so several shapes are tried and the
 *  raw line is always kept for the repair prompt. */
fun parseShaderErrors(message: String?): List<ShaderError> {
    if (message.isNullOrBlank()) return listOf(ShaderError(0, "shader 编译失败（无错误信息）"))
    val out = mutableListOf<ShaderError>()
    val pats = listOf(
        Regex("""(?:error|Error)(?:\s+at)?\s+line\s+(\d+)\s*[:\-]?\s*(.*)"""),
        Regex("""^(\d+)\s*:\s*(?:error\s*:\s*)?(.*)$"""),
        Regex("""line\s+(\d+)\s*,\s*column\s+\d+\s*[:\-]?\s*(.*)""", RegexOption.IGNORE_CASE)
    )
    for (line in message.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
        var matched = false
        for (p in pats) {
            val m = p.find(line) ?: continue
            out += ShaderError(m.groupValues[1].toIntOrNull() ?: 0,
                m.groupValues[2].trim().ifEmpty { line }, line)
            matched = true; break
        }
        if (!matched && line.contains("error", true)) out += ShaderError(0, line, line)
    }
    if (out.isEmpty()) out += ShaderError(0, message.trim().take(400), message.trim())
    return out.take(12)
}

/**
 * Static lint + real compile check.
 * @param allowedUniforms whitelist; null = any declared uniform allowed.
 * @param requiredUniforms must be declared (missing = warning, code may
 *        legitimately be static; the caller decides if that matters).
 */
fun checkShader(src: String, allowedUniforms: Set<String>? = null,
                requiredUniforms: Set<String> = emptySet()): ShaderCheck {
    val errors = mutableListOf<ShaderError>()
    val warnings = mutableListOf<String>()
    val code = src.trim()
    if (code.isEmpty()) return ShaderCheck(false, false, false,
        listOf(ShaderError(0, "shader 代码为空")))
    if (code.length > 20000) errors += ShaderError(0, "shader 过长（${code.length} 字符，上限 20000）")
    if (!Regex("""half4\s+main\s*\(\s*(float2|vec2)\s+\w+\s*\)""").containsMatchIn(code) &&
        !code.contains("main("))
        errors += ShaderError(0, "缺少入口 half4 main(float2 fragCoord)")
    val lower = code.lowercase()
    for (b in bannedTokens) if (lower.contains(b))
        errors += ShaderError(lineOf(code, b), "禁用 token：$b（只允许纯数学 AGSL）")
    if (code.count { it == '{' } != code.count { it == '}' })
        errors += ShaderError(0, "花括号不配平：{ ${code.count { it == '{' }} 个 / } ${code.count { it == '}' }} 个")
    if (code.count { it == '(' } != code.count { it == ')' })
        errors += ShaderError(0, "圆括号不配平")
    val uniforms = declaredUniforms(code)
    if (allowedUniforms != null) for ((name, _) in uniforms)
        if (name !in allowedUniforms)
            errors += ShaderError(lineOf(code, name),
                "uniform $name 不在白名单 ${allowedUniforms.joinToString()} 内")
    for (req in requiredUniforms)
        if (uniforms.none { it.first == req }) warnings += "未声明 uniform $req（画面可能静止）"
    if (errors.isNotEmpty())
        return ShaderCheck(false, false, false, errors, warnings, uniforms.map { it.first })

    if (Build.VERSION.SDK_INT < 33)
        return ShaderCheck(true, compiled = false, skippedCompile = true,
            warnings = warnings + "Android <13 无 RuntimeShader，只做静态检查",
            declaredUniforms = uniforms.map { it.first })

    val shader = try { RuntimeShader(code) } catch (e: Exception) {
        return ShaderCheck(false, compiled = true, skippedCompile = false,
            errors = parseShaderErrors(e.message), warnings = warnings,
            declaredUniforms = uniforms.map { it.first })
    }
    // Probe declared uniforms: an optimized-out uniform throws here, which
    // is only a warning (draw code setting it would need the same guard).
    for ((name, type) in uniforms) {
        try {
            when {
                type.endsWith("2") -> shader.setFloatUniform(name, 0f, 0f)
                type.endsWith("3") -> shader.setFloatUniform(name, 0f, 0f, 0f)
                type.endsWith("4") -> shader.setFloatUniform(name, 0f, 0f, 0f, 0f)
                type == "int" -> shader.setIntUniform(name, 0)
                else -> shader.setFloatUniform(name, 0f)
            }
        } catch (e: Exception) {
            warnings += "uniform $name 已声明但被优化掉/不可设置（${e.message?.take(60)}）"
        }
    }
    return ShaderCheck(true, compiled = true, skippedCompile = false,
        warnings = warnings, declaredUniforms = uniforms.map { it.first })
}

private fun lineOf(code: String, needle: String): Int {
    val idx = code.lowercase().indexOf(needle.lowercase())
    return if (idx < 0) 0 else code.substring(0, idx).count { it == '\n' } + 1
}

/** Precheck for hotupdate/market shaders using the ShaderBg uniform contract. */
fun checkHotShader(src: String): ShaderCheck = checkShader(src,
    allowedUniforms = setOf("u_time", "u_res", "u_accent", "u_levels", "u_beat", "u_mode"),
    requiredUniforms = setOf("u_time", "u_res"))

// ---------------------------------------------------------------- repair loop

data class ShaderAttempt(val round: Int, val code: String, val check: ShaderCheck)
data class ShaderGenResult(val code: String?, val attempts: List<ShaderAttempt>) {
    val rounds: Int get() = attempts.size
    val lastCheck: ShaderCheck? get() = attempts.lastOrNull()?.check
    fun summary(): String = when {
        code != null && rounds <= 1 -> "AI shader 一次编译通过"
        code != null -> "AI shader 第 $rounds 轮编译通过（错误回喂修复 ${rounds - 1} 次）"
        else -> "AI shader $rounds 轮仍未通过编译，已回退素材库：" +
            (lastCheck?.errors?.firstOrNull()?.let {
                (if (it.line > 0) "第 ${it.line} 行 " else "") + it.message.take(80)
            } ?: "无代码")
    }
}

/** Prompt that feeds the exact compiler errors back to the model. */
fun shaderRepairPrompt(task: String, prevCode: String, check: ShaderCheck, round: Int): String =
    "你上一版 AGSL shader 编译失败（第 $round 次修复）。原始要求：$task\n" +
    "上一版代码：\n```\n${prevCode.take(6000)}\n```\n" +
    "编译器报错（行号对应上面代码）：\n${check.errorText().take(2000)}\n" +
    "只修报错处，保持画面意图和 uniforms 不变。注意 AGSL 不是 GLSL：" +
    "类型用 float/float2/float3/float4（vec2 等也行），入口 half4 main(float2 fragCoord)，" +
    "没有 texture/sampler/while/for，不要 #version 或 precision 声明。" +
    "只输出修复后的完整代码，不要解释，不要 markdown 围栏。"

/**
 * Generate → compile-check → feed errors back → regenerate, up to
 * [maxRounds] total attempts. [generate] receives the prompt for this
 * round (round 1 = [task] itself) and returns raw model text or null.
 */
fun shaderRepairLoop(task: String, maxRounds: Int = 3,
                     allowedUniforms: Set<String>? = null,
                     requiredUniforms: Set<String> = emptySet(),
                     onProgress: ((String) -> Unit)? = null,
                     generate: (prompt: String, round: Int) -> String?): ShaderGenResult {
    val attempts = mutableListOf<ShaderAttempt>()
    var prompt = task
    for (round in 1..maxRounds.coerceAtLeast(1)) {
        val raw = try { generate(prompt, round) } catch (e: Exception) { null }
        val code = raw?.replace("```agsl", "")?.replace("```glsl", "")
            ?.replace("```", "")?.trim().orEmpty()
        if (code.isEmpty()) {
            attempts += ShaderAttempt(round, code,
                ShaderCheck(false, false, false, listOf(ShaderError(0, "模型未返回代码"))))
            onProgress?.invoke("AI shader 第 $round 轮无代码")
            break
        }
        val check = checkShader(code, allowedUniforms, requiredUniforms)
        attempts += ShaderAttempt(round, code, check)
        if (check.ok) {
            onProgress?.invoke("AI shader 第 $round 轮编译通过" +
                if (check.skippedCompile) "（静态检查，系统 <13）" else "（真机实编译）")
            return ShaderGenResult(code, attempts)
        }
        onProgress?.invoke("AI shader 第 $round 轮编译失败：" +
            (check.errors.firstOrNull()?.message?.take(60) ?: "") +
            if (round < maxRounds) "，错误回喂修复中…" else "")
        prompt = shaderRepairPrompt(task, code, check, round)
    }
    return ShaderGenResult(null, attempts)
}

// ---------------------------------------------------------------- concrete AI path

val AI_SHADER_UNIFORMS = setOf("uTime", "uRes", "uMain", "uSecond")

/**
 * Drop-in upgrade of AiBg.aiShaderCode(): same endpoint/model/uniform
 * contract, but compile errors are fed back for up to [maxRounds] rounds
 * instead of giving up after one try. Returns code=null on total failure
 * (caller falls back to the material library, as before).
 */
fun aiShaderCodeChecked(song: Song, key: String, summary: String, maxRounds: Int = 3,
                        onProgress: ((String) -> Unit)? = null): ShaderGenResult {
    if (key.isBlank()) return ShaderGenResult(null, emptyList())
    val task = "按总结写一个 AGSL fragment shader 背景。只用 uniforms: " +
        "float uTime; float2 uRes; float3 uMain; float3 uSecond;" +
        "入口 half4 main(float2 fragCoord)。克制高级感、慢、细颗粒。" +
        "只输出代码不要解释。歌名 ${song.title} 歌手 ${song.artist}。总结：$summary"
    return shaderRepairLoop(task, maxRounds, AI_SHADER_UNIFORMS,
        requiredUniforms = setOf("uTime", "uRes"), onProgress) { prompt, _ ->
        val body = org.json.JSONObject().put("model", "glm-4.7-flash").put("messages",
            org.json.JSONArray().put(org.json.JSONObject().put("role", "user")
                .put("content", prompt)))
        val r = AiBgPipeline.httpJson(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body)
        r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content")
    }
}
