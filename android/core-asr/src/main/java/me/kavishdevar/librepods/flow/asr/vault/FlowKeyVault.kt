package me.kavishdevar.librepods.flow.asr.vault

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.KeyPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Single labeled API key record stored encrypted at rest inside [FlowKeyVault].
 */
data class ApiKeyEntry(
    val id: String = UUID.randomUUID().toString(),
    val vendor: ApiVendor,
    val label: String,
    val secret: String,
    val paidTier: Boolean = false,
    val zdrEnabled: Boolean = false,
    val customBaseUrl: String? = null,
    val enabled: Boolean = true,
    val cooldownUntilMs: Long = 0L,
    val lastUsedAtMs: Long = 0L,
    val lastError: String? = null,
) {
    /** Never expose raw API secrets in UI lists or logs. */
    fun maskedSecret(): String {
        val s = secret.trim()
        return when {
            s.length <= 8 -> "••••••••"
            else -> "${s.take(4)}••••${s.takeLast(4)}"
        }
    }

    fun isCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean = cooldownUntilMs > nowMs

    fun resolvedBaseUrl(): String = customBaseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: vendor.defaultBaseUrl
}

/**
 * Snapshot of encrypted vault metadata and runtime key-selection policy.
 */
data class VaultSnapshot(
    val policy: KeyPolicy = KeyPolicy.MANUAL_ACTIVE,
    val keys: List<ApiKeyEntry> = emptyList(),
    val activeKeyByVendor: Map<ApiVendor, String> = emptyMap(),
    val capabilityBindings: Map<KeyCapability, String> = emptyMap(),
)

/**
 * Outcome of resolving a key for a given capability/vendor, including failover audit info.
 */
data class KeyResolution(
    val entry: ApiKeyEntry,
    val usedFailover: Boolean = false,
    val policyUsed: KeyPolicy,
)

/**
 * AEAD encryption contract backing [FlowKeyVault] (Android Keystore AES-256-GCM in production;
 * injectable in JVM unit tests). Avoids deprecated `EncryptedSharedPreferences`.
 */
interface VaultCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

/**
 * Atomic byte-storage contract (backed by `AtomicFile` in `filesDir/flow/vault.enc`, excluded from cloud backup).
 */
interface VaultStorage {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
    fun clear()
}

class AndroidKeystoreGcmCipher(
    private val keyAlias: String = KEY_ALIAS,
) : VaultCipher {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(AAD)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext)
        return ByteArray(1 + iv.size + encrypted.size).apply {
            this[0] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 1, iv.size)
            System.arraycopy(encrypted, 0, this, 1 + iv.size, encrypted.size)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > 2) { "Corrupt vault payload" }
        val ivLen = ciphertext[0].toInt() and 0xFF
        require(ivLen in 12..16 && ciphertext.size > 1 + ivLen) { "Invalid GCM IV length" }
        val iv = ciphertext.copyOfRange(1, 1 + ivLen)
        val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(AAD)
        return cipher.doFinal(body)
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pro_flow_vault_aes256_gcm_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        val AAD = "pro.flow.vault.v1".toByteArray(Charsets.UTF_8)
    }
}

class AtomicFileVaultStorage(private val file: File) : VaultStorage {
    override fun read(): ByteArray? {
        if (!file.exists()) return null
        return runCatching { AtomicFile(file).readFully() }.getOrNull()
    }

    override fun write(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (t: Throwable) {
            atomic.failWrite(out)
            throw t
        }
    }

    override fun clear() {
        runCatching { AtomicFile(file).delete() }
    }
}

/**
 * Multi-key vendor-agnostic encrypted vault implementing all four selectable key strategies:
 * 1. [KeyPolicy.MANUAL_ACTIVE]
 * 2. [KeyPolicy.PER_CAPABILITY]
 * 3. [KeyPolicy.EXPLICIT_FAILOVER]
 * 4. [KeyPolicy.ROUND_ROBIN_POOL]
 */
class FlowKeyVault(
    private val cipher: VaultCipher,
    private val storage: VaultStorage,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(context: Context) : this(
        cipher = AndroidKeystoreGcmCipher(),
        storage = AtomicFileVaultStorage(File(context.applicationContext.filesDir, "flow/vault.enc")),
    )

    private val lock = Any()
    private val roundRobinCursor = mutableMapOf<ApiVendor, Int>()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<VaultSnapshot> = _state.asStateFlow()

    val current: VaultSnapshot get() = _state.value

    fun setPolicy(policy: KeyPolicy) = mutate { it.copy(policy = policy) }

    fun upsertKey(entry: ApiKeyEntry, makeActive: Boolean = false): ApiKeyEntry {
        val cleaned = entry.copy(
            label = entry.label.trim().ifEmpty { "${entry.vendor.displayName} Key" },
            secret = entry.secret.trim(),
            customBaseUrl = entry.customBaseUrl?.trim()?.takeIf { it.isNotEmpty() },
        )
        mutate { snap ->
            val updated = snap.keys.filterNot { it.id == cleaned.id } + cleaned
            val active = snap.activeKeyByVendor.toMutableMap()
            if (makeActive || active[cleaned.vendor] == null) {
                active[cleaned.vendor] = cleaned.id
            }
            snap.copy(keys = updated, activeKeyByVendor = active)
        }
        return cleaned
    }

    fun deleteKey(id: String) = mutate { snap ->
        val remaining = snap.keys.filterNot { it.id == id }
        val active = snap.activeKeyByVendor.toMutableMap()
        for (vendor in ApiVendor.entries) {
            if (active[vendor] == id) {
                val replacement = remaining.firstOrNull { it.vendor == vendor && it.enabled }?.id
                if (replacement != null) active[vendor] = replacement else active.remove(vendor)
            }
        }
        val bindings = snap.capabilityBindings.filterValues { it != id }
        snap.copy(keys = remaining, activeKeyByVendor = active, capabilityBindings = bindings)
    }

    fun setActiveKey(vendor: ApiVendor, keyId: String) = mutate { snap ->
        if (snap.keys.none { it.id == keyId && it.vendor == vendor }) snap
        else snap.copy(activeKeyByVendor = snap.activeKeyByVendor + (vendor to keyId))
    }

    fun bindCapability(capability: KeyCapability, keyId: String?) = mutate { snap ->
        val next = snap.capabilityBindings.toMutableMap()
        if (keyId == null) next.remove(capability) else next[capability] = keyId
        snap.copy(capabilityBindings = next)
    }

    /**
     * Resolves the key that should serve [capability] for [preferredVendor] under the user's chosen [KeyPolicy].
     */
    fun resolveKey(
        capability: KeyCapability,
        preferredVendor: ApiVendor? = null,
    ): KeyResolution? = synchronized(lock) {
        val snap = _state.value
        val now = clock()

        fun enabledFor(vendor: ApiVendor?): List<ApiKeyEntry> = snap.keys.filter {
            it.enabled && it.secret.isNotBlank() && (vendor == null || it.vendor == vendor)
        }

        val candidates = enabledFor(preferredVendor)
        if (candidates.isEmpty()) return null

        val primary: ApiKeyEntry? = when (snap.policy) {
            KeyPolicy.PER_CAPABILITY -> {
                val boundId = snap.capabilityBindings[capability]
                val bound = boundId?.let { id -> snap.keys.firstOrNull { it.id == id && it.enabled } }
                if (bound != null && (preferredVendor == null || bound.vendor == preferredVendor)) {
                    bound
                } else {
                    selectActive(snap, candidates, preferredVendor)
                }
            }

            KeyPolicy.MANUAL_ACTIVE -> selectActive(snap, candidates, preferredVendor)

            KeyPolicy.EXPLICIT_FAILOVER -> {
                val active = selectActive(snap, candidates, preferredVendor)
                if (active != null && !active.isCoolingDown(now)) {
                    active
                } else {
                    val backup = candidates.firstOrNull { it.id != active?.id && !it.isCoolingDown(now) }
                    if (backup != null) {
                        return KeyResolution(backup, usedFailover = true, policyUsed = snap.policy)
                    }
                    active
                }
            }

            KeyPolicy.ROUND_ROBIN_POOL -> {
                val healthy = candidates.filterNot { it.isCoolingDown(now) }.ifEmpty { candidates }
                val bucket = preferredVendor ?: healthy.first().vendor
                val idx = roundRobinCursor.getOrDefault(bucket, 0) % healthy.size
                roundRobinCursor[bucket] = (idx + 1) % healthy.size
                healthy[idx]
            }
        }

        primary?.let { KeyResolution(it, usedFailover = false, policyUsed = snap.policy) }
    }

    /** Records successful use and clears stale errors on the winning key. */
    fun recordSuccess(keyId: String) = mutate { snap ->
        val now = clock()
        snap.copy(
            keys = snap.keys.map {
                if (it.id == keyId) it.copy(lastUsedAtMs = now, lastError = null, cooldownUntilMs = 0L)
                else it
            }
        )
    }

    /**
     * Records an HTTP error (such as 429 rate limit or 401/403 auth failure) and applies a cooldown window
     * so [KeyPolicy.EXPLICIT_FAILOVER] or [KeyPolicy.ROUND_ROBIN_POOL] can route cleanly to a backup.
     */
    fun recordFailure(
        keyId: String,
        httpStatus: Int,
        reason: String,
        retryAfterMs: Long? = null,
    ) = mutate { snap ->
        val now = clock()
        val cooldown = when {
            retryAfterMs != null && retryAfterMs > 0L -> retryAfterMs.coerceAtMost(3_600_000L)
            httpStatus == 429 -> 60_000L
            httpStatus == 401 || httpStatus == 403 -> 300_000L
            else -> 15_000L
        }
        snap.copy(
            keys = snap.keys.map {
                if (it.id == keyId) it.copy(cooldownUntilMs = now + cooldown, lastError = "HTTP $httpStatus: $reason")
                else it
            }
        )
    }

    fun clearCooldown(keyId: String) = mutate { snap ->
        snap.copy(
            keys = snap.keys.map {
                if (it.id == keyId) it.copy(cooldownUntilMs = 0L, lastError = null)
                else it
            }
        )
    }

    private fun selectActive(
        snap: VaultSnapshot,
        candidates: List<ApiKeyEntry>,
        preferredVendor: ApiVendor?,
    ): ApiKeyEntry? {
        val vendor = preferredVendor ?: candidates.first().vendor
        val activeId = snap.activeKeyByVendor[vendor]
        return candidates.firstOrNull { it.id == activeId } ?: candidates.firstOrNull()
    }

    private fun mutate(transform: (VaultSnapshot) -> VaultSnapshot) {
        synchronized(lock) {
            val next = transform(_state.value)
            persistLocked(next)
            _state.value = next
        }
    }

    private fun persistLocked(snap: VaultSnapshot) {
        val json = JSONObject().apply {
            put("policy", snap.policy.name)
            put("keys", JSONArray().apply {
                for (k in snap.keys) {
                    put(JSONObject().apply {
                        put("id", k.id)
                        put("vendor", k.vendor.name)
                        put("label", k.label)
                        put("secret", k.secret)
                        put("paidTier", k.paidTier)
                        put("zdrEnabled", k.zdrEnabled)
                        if (k.customBaseUrl != null) put("customBaseUrl", k.customBaseUrl)
                        put("enabled", k.enabled)
                        put("cooldownUntilMs", k.cooldownUntilMs)
                        put("lastUsedAtMs", k.lastUsedAtMs)
                        if (k.lastError != null) put("lastError", k.lastError)
                    })
                }
            })
            put("activeKeyByVendor", JSONObject().apply {
                for ((v, id) in snap.activeKeyByVendor) put(v.name, id)
            })
            put("capabilityBindings", JSONObject().apply {
                for ((cap, id) in snap.capabilityBindings) put(cap.name, id)
            })
        }
        val plaintext = json.toString().toByteArray(Charsets.UTF_8)
        storage.write(cipher.encrypt(plaintext))
    }

    private fun load(): VaultSnapshot {
        val encrypted = storage.read() ?: return VaultSnapshot()
        return runCatching {
            val plaintext = cipher.decrypt(encrypted).toString(Charsets.UTF_8)
            val json = JSONObject(plaintext)
            val policy = runCatching { KeyPolicy.valueOf(json.optString("policy")) }
                .getOrDefault(KeyPolicy.MANUAL_ACTIVE)
            val keysArr = json.optJSONArray("keys") ?: JSONArray()
            val keys = buildList {
                for (i in 0 until keysArr.length()) {
                    val o = keysArr.optJSONObject(i) ?: continue
                    val vendor = runCatching { ApiVendor.valueOf(o.optString("vendor")) }.getOrNull() ?: continue
                    val secret = o.optString("secret")
                    if (secret.isBlank()) continue
                    add(
                        ApiKeyEntry(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            vendor = vendor,
                            label = o.optString("label").ifBlank { "${vendor.displayName} Key" },
                            secret = secret,
                            paidTier = o.optBoolean("paidTier", false),
                            zdrEnabled = o.optBoolean("zdrEnabled", false),
                            customBaseUrl = o.optString("customBaseUrl").takeIf { it.isNotBlank() },
                            enabled = o.optBoolean("enabled", true),
                            cooldownUntilMs = o.optLong("cooldownUntilMs", 0L),
                            lastUsedAtMs = o.optLong("lastUsedAtMs", 0L),
                            lastError = o.optString("lastError").takeIf { it.isNotBlank() },
                        )
                    )
                }
            }
            val activeObj = json.optJSONObject("activeKeyByVendor")
            val active = buildMap {
                if (activeObj != null) {
                    val it = activeObj.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        runCatching { ApiVendor.valueOf(k) }.getOrNull()?.let { v ->
                            val id = activeObj.optString(k)
                            if (id.isNotBlank()) put(v, id)
                        }
                    }
                }
            }
            val bindObj = json.optJSONObject("capabilityBindings")
            val bindings = buildMap {
                if (bindObj != null) {
                    val it = bindObj.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        runCatching { KeyCapability.valueOf(k) }.getOrNull()?.let { cap ->
                            val id = bindObj.optString(k)
                            if (id.isNotBlank()) put(cap, id)
                        }
                    }
                }
            }
            VaultSnapshot(policy = policy, keys = keys, activeKeyByVendor = active, capabilityBindings = bindings)
        }.getOrDefault(VaultSnapshot())
    }
}
