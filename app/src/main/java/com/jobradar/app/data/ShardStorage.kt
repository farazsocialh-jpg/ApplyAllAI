package com.jobradar.app.data

import com.jobradar.core.sync.ShardStorageVerifier
import java.io.File

/**
 * On-disk cache for edge shards. Every cached shard is accompanied by a
 * sidecar file holding its sha256 so a later read can detect corruption and
 * fall back to the network instead of serving bad data.
 */
object ShardStorage {

    fun shardFile(cacheDir: File?, key: String): File? =
        cacheDir?.let { File(it, "$key.json.gz").apply { parentFile?.mkdirs() } }

    fun sidecar(file: File): File = File(file.parentFile, file.name + ".sha256")

    /** Persist [bytes] and record its sha256 sidecar. */
    fun save(file: File, bytes: ByteArray) {
        file.writeBytes(bytes)
        sidecar(file).writeText(ShardStorageVerifier.sha256(file).orEmpty())
    }

    /** True when the shard and its sidecar agree. */
    fun verify(file: File): Boolean {
        val expected = runCatching { sidecar(file).readText().trim() }.getOrNull().orEmpty()
        if (expected.isBlank()) return true // legacy cache without sidecar
        return ShardStorageVerifier.verify(file, expected)
    }

    /** Read verified bytes, or null if missing/corrupt (cache is then deleted). */
    fun readVerified(file: File): ByteArray? {
        if (!file.exists()) return null
        if (!verify(file)) {
            file.delete()
            sidecar(file).delete()
            return null
        }
        return runCatching { file.readBytes() }.getOrNull()
    }
}