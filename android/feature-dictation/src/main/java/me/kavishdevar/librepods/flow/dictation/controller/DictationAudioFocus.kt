package me.kavishdevar.librepods.flow.dictation.controller

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Pauses music and videos while the microphone is listening, so their sound does not end up in the
 * dictation. Android's "audio focus" is the shared rule apps follow for who may play sound; players
 * carry on by themselves when it is handed back.
 */
internal class DictationAudioFocus(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    @Synchronized
    fun pauseOtherSound() {
        if (request != null) return
        val manager = audioManager ?: return
        val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { }
            .build()
        // A refusal (for example during a phone call) is fine: dictation still records.
        runCatching { manager.requestAudioFocus(next) }
        request = next
    }

    @Synchronized
    fun release() {
        val held = request ?: return
        request = null
        runCatching { audioManager?.abandonAudioFocusRequest(held) }
    }
}
