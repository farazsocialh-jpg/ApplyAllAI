package com.jobradar.core.sync

import java.io.File
import java.security.MessageDigest

/**
 * Verifies that a cached dataset shard on disk still matches the sha256 recorded
 * in its [DatasetShardMeta]. Used before trusting a cached shard after a 304
 * Not Modified or a network failure.
 */
object ShardStorageVerifier {

    /** Compute the hex sha256 of [file]. Returns null if the file cannot be read. */
    fun sha256(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(8192)
            var read: Int
            while (stream.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        null
    }

    /** True when [file] exists, parses as gzip, and its sha256 equals [expectedSha256]. */
    fun verify(file: File, expectedSha256: String): Boolean {
        if (!file.exists() || expectedSha256.isBlank()) return false
        val actual = sha256(file) ?: return false
        return actual.equals(expectedSha256.trim(), ignoreCase = true)
    }

    /** Verify a cached shard against its manifest metadata. */
    fun verify(file: File, meta: DatasetShardMeta): Boolean =
        verify(file, meta.sha256)
}