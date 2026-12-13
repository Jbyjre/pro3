package me.kavishdevar.librepods.presentation.overlays

/** Bounded duplicate suppression; repeated Bluetooth reports don't keep a pop-up alive. */
internal class PopupGate {
    private data class Seen(val at: Long, val key: String?)
    private val last = LinkedHashMap<IslandEvent, Seen>(32, 0.75f, true)

    fun accept(event: IslandEvent, now: Long, dedupKey: String? = null): Boolean {
        val before = last[event]
        if (before != null && before.key == dedupKey && now - before.at in 0 until 2_000L) return false
        last[event] = Seen(now, dedupKey)
        if (last.size > 24) last.remove(last.keys.first())
        return true
    }
}
