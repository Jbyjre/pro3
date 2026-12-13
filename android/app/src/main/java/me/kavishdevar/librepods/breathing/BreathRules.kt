package me.kavishdevar.librepods.breathing

import org.json.JSONObject

/**
 * A rule for one app, laid over the general settings. Anything left empty follows the general setting.
 * This is how a few apps are made harder to open than the rest, or given their own reminder line.
 */
data class AppRule(
    val mode: PauseMode? = null,
    val durationMs: Long? = null,
    val customWords: String? = null,
) {
    val normalizedWords: String? get() = customWords?.let(BreathOptions::cleanCustom)?.takeIf { it.isNotEmpty() }
    val isDefault: Boolean get() = mode == null && durationMs == null && normalizedWords == null
}

object BreathRules {
    fun encode(rules: Map<String, AppRule>): String {
        val out = JSONObject()
        for ((pkg, rule) in rules) {
            if (rule.isDefault) continue
            out.put(pkg, JSONObject().apply {
                rule.mode?.let { put("mode", it.key) }
                rule.durationMs?.let { put("ms", BreathOptions.clampAppDuration(it)) }
                rule.normalizedWords?.let { put("words", it) }
            })
        }
        return out.toString()
    }

    /** Bad or missing text is no rules at all, never a crash. */
    fun decode(json: String?): Map<String, AppRule> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(json)
            buildMap {
                for (pkg in root.keys()) {
                    val o = root.optJSONObject(pkg) ?: continue
                    val words = o.optString("words", "").let(BreathOptions::cleanCustom).takeIf { it.isNotEmpty() }
                    val rule = AppRule(
                        mode = PauseMode.from(o.optString("mode", "")),
                        durationMs = o.optLong("ms", -1L).takeIf { it > 0L }?.let(BreathOptions::clampAppDuration),
                        customWords = words,
                    )
                    if (!rule.isDefault) put(pkg, rule)
                }
            }
        }.getOrDefault(emptyMap())
    }
}
