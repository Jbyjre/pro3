package me.kavishdevar.librepods.flow.asr.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import org.json.JSONArray
import java.io.File

/**
 * Durable repository for dictation sessions. Backed by WAL-mode SQLite so long rambles survive
 * network failures, app crashes, and Android Low Memory Killer evictions.
 */
interface FlowSessionRepository {
    val sessions: StateFlow<List<DictationSession>>
    fun createRecordingSession(
        audioFile: File,
        targetPackage: String?,
        targetAppName: String?,
        persona: DictationPersona,
        executionMode: ExecutionMode,
        nowMs: Long = System.currentTimeMillis(),
    ): DictationSession

    fun update(session: DictationSession)
    fun getById(id: Long): DictationSession?
    fun delete(id: Long)
    fun recoverInterruptedSessions(): Int
    fun refresh()
}

class SqliteFlowSessionStore(
    private val context: Context,
    dbName: String = DB_NAME,
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION), FlowSessionRepository {

    private val lock = Any()
    private val _sessions = MutableStateFlow<List<DictationSession>>(emptyList())
    override val sessions: StateFlow<List<DictationSession>> = _sessions.asStateFlow()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                audio_path TEXT NOT NULL,
                audio_bytes INTEGER NOT NULL,
                target_package TEXT,
                target_app_name TEXT,
                persona TEXT NOT NULL,
                execution_mode TEXT NOT NULL,
                status TEXT NOT NULL,
                raw_transcript TEXT NOT NULL,
                polished_transcript TEXT NOT NULL,
                alternate_transcript TEXT,
                winning_engine TEXT,
                alternate_engine TEXT,
                key_label_used TEXT,
                error_message TEXT,
                waveform_peaks_json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_flow_sessions_created ON $TABLE (created_at_ms DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun recordingsDir(): File = File(context.filesDir, "flow/recordings").apply { mkdirs() }

    fun newAudioFile(nowMs: Long = System.currentTimeMillis()): File =
        File(recordingsDir(), "flow_$nowMs.wav")

    override fun createRecordingSession(
        audioFile: File,
        targetPackage: String?,
        targetAppName: String?,
        persona: DictationPersona,
        executionMode: ExecutionMode,
        nowMs: Long,
    ): DictationSession = synchronized(lock) {
        val cv = ContentValues().apply {
            put("created_at_ms", nowMs)
            put("updated_at_ms", nowMs)
            put("duration_ms", 0L)
            put("audio_path", audioFile.absolutePath)
            put("audio_bytes", 0L)
            put("target_package", targetPackage)
            put("target_app_name", targetAppName)
            put("persona", persona.name)
            put("execution_mode", executionMode.name)
            put("status", SessionStatus.RECORDING.name)
            put("raw_transcript", "")
            put("polished_transcript", "")
            putNull("alternate_transcript")
            putNull("winning_engine")
            putNull("alternate_engine")
            putNull("key_label_used")
            putNull("error_message")
            put("waveform_peaks_json", "[]")
        }
        val id = writableDatabase.insertOrThrow(TABLE, null, cv)
        val created = DictationSession(
            id = id,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
            durationMs = 0L,
            audioPath = audioFile.absolutePath,
            audioBytes = 0L,
            targetPackage = targetPackage,
            targetAppName = targetAppName,
            persona = persona,
            executionMode = executionMode,
            status = SessionStatus.RECORDING,
        )
        publishLocked()
        created
    }

    override fun update(session: DictationSession) {
        synchronized(lock) {
            val cv = ContentValues().apply {
                put("updated_at_ms", session.updatedAtMs)
                put("duration_ms", session.durationMs)
                put("audio_path", session.audioPath)
                put("audio_bytes", session.audioBytes)
                put("target_package", session.targetPackage)
                put("target_app_name", session.targetAppName)
                put("persona", session.persona.name)
                put("execution_mode", session.executionMode.name)
                put("status", session.status.name)
                put("raw_transcript", session.rawTranscript)
                put("polished_transcript", session.polishedTranscript)
                put("alternate_transcript", session.alternateTranscript)
                put("winning_engine", session.winningEngine?.name)
                put("alternate_engine", session.alternateEngine?.name)
                put("key_label_used", session.keyLabelUsed)
                put("error_message", session.errorMessage)
                put("waveform_peaks_json", encodePeaks(session.waveformPeaks))
            }
            writableDatabase.update(TABLE, cv, "id = ?", arrayOf(session.id.toString()))
            publishLocked()
        }
    }

    override fun getById(id: Long): DictationSession? = synchronized(lock) {
        readableDatabase.query(TABLE, null, "id = ?", arrayOf(id.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) readRow(c) else null
        }
    }

    override fun delete(id: Long) {
        synchronized(lock) {
            val existing = getById(id)
            writableDatabase.delete(TABLE, "id = ?", arrayOf(id.toString()))
            if (existing != null) {
                runCatching { File(existing.audioPath).delete() }
            }
            publishLocked()
        }
    }

    override fun recoverInterruptedSessions(): Int = synchronized(lock) {
        var recovered = 0
        val all = queryAllLocked()
        for (session in all) {
            if (session.status != SessionStatus.RECORDING && session.status != SessionStatus.PROCESSING) continue
            val file = File(session.audioPath)
            val inspected = WavHeaderRepair.repairAndInspect(file)
            if (inspected.valid && inspected.durationMs >= 200L) {
                val updated = session.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    durationMs = if (inspected.durationMs > 0L) inspected.durationMs else session.durationMs,
                    audioBytes = inspected.dataBytes,
                    status = SessionStatus.NEEDS_RECOVERY,
                    errorMessage = session.errorMessage ?: "Recording was interrupted — audio saved safely on disk.",
                    waveformPeaks = if (inspected.peaks.isNotEmpty()) inspected.peaks else session.waveformPeaks,
                )
                update(updated)
                recovered++
            } else if (session.bestText.isBlank()) {
                writableDatabase.delete(TABLE, "id = ?", arrayOf(session.id.toString()))
                runCatching { file.delete() }
            }
        }
        pruneEmptySessionsLocked()
        publishLocked()
        recovered
    }

    /** Automatically removes empty/silent sessions with zero words so history stays clean. */
    fun pruneEmptySessions(): Int = synchronized(lock) {
        val removed = pruneEmptySessionsLocked()
        if (removed > 0) publishLocked()
        removed
    }

    private fun pruneEmptySessionsLocked(): Int {
        var removed = 0
        val all = queryAllLocked()
        for (session in all) {
            if (session.bestText.isNotBlank()) continue
            val file = File(session.audioPath)
            val missingOrTiny = !file.exists() || file.length() <= 44L
            val shortIdle = session.durationMs < 200L && session.status != SessionStatus.RECORDING
            val emptyCompleted = session.status == SessionStatus.COMPLETED
            if (emptyCompleted || shortIdle || (missingOrTiny && session.status != SessionStatus.RECORDING)) {
                writableDatabase.delete(TABLE, "id = ?", arrayOf(session.id.toString()))
                runCatching { file.delete() }
                removed++
            }
        }
        return removed
    }

    override fun refresh() {
        synchronized(lock) { publishLocked() }
    }

    private fun publishLocked() {
        _sessions.value = queryAllLocked()
    }

    private fun queryAllLocked(): List<DictationSession> {
        val list = ArrayList<DictationSession>()
        readableDatabase.query(TABLE, null, null, null, null, null, "created_at_ms DESC", "120").use { c ->
            while (c.moveToNext()) list.add(readRow(c))
        }
        return list
    }

    private fun readRow(c: Cursor): DictationSession = DictationSession(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
        updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        audioPath = c.getString(c.getColumnIndexOrThrow("audio_path")),
        audioBytes = c.getLong(c.getColumnIndexOrThrow("audio_bytes")),
        targetPackage = c.getStringOrNull("target_package"),
        targetAppName = c.getStringOrNull("target_app_name"),
        persona = enumOrDefault(c.getString(c.getColumnIndexOrThrow("persona")), DictationPersona.AUTO),
        executionMode = enumOrDefault(c.getString(c.getColumnIndexOrThrow("execution_mode")), ExecutionMode.CLOUD_PRIMARY),
        status = enumOrDefault(c.getString(c.getColumnIndexOrThrow("status")), SessionStatus.NEEDS_RECOVERY),
        rawTranscript = c.getString(c.getColumnIndexOrThrow("raw_transcript")),
        polishedTranscript = c.getString(c.getColumnIndexOrThrow("polished_transcript")),
        alternateTranscript = c.getStringOrNull("alternate_transcript"),
        winningEngine = c.getStringOrNull("winning_engine")?.let { enumOrNull<EngineTag>(it) },
        alternateEngine = c.getStringOrNull("alternate_engine")?.let { enumOrNull<EngineTag>(it) },
        keyLabelUsed = c.getStringOrNull("key_label_used"),
        errorMessage = c.getStringOrNull("error_message"),
        waveformPeaks = decodePeaks(c.getString(c.getColumnIndexOrThrow("waveform_peaks_json"))),
    )

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun encodePeaks(peaks: List<Float>): String = JSONArray().apply {
        for (p in peaks) put(p.toDouble())
    }.toString()

    private fun decodePeaks(raw: String): List<Float> = runCatching {
        val arr = JSONArray(raw)
        List(arr.length()) { i -> arr.optDouble(i, 0.0).toFloat().coerceIn(0f, 1f) }
    }.getOrDefault(emptyList())

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T =
        raw?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private inline fun <reified T : Enum<T>> enumOrNull(raw: String): T? =
        runCatching { enumValueOf<T>(raw) }.getOrNull()

    companion object {
        const val DB_NAME = "flow_sessions.db"
        private const val DB_VERSION = 1
        private const val TABLE = "dictation_sessions"
    }
}
