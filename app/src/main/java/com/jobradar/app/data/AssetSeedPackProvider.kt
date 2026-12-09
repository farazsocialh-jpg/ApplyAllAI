package com.jobradar.app.data

import android.content.Context
import com.jobradar.core.jobs.SeedPackProvider
import com.jobradar.core.jobs.UnifiedJob
import java.io.InputStream
import java.util.zip.GZIPInputStream

class AssetSeedPackProvider(private val context: Context) : SeedPackProvider {
    override fun open(region: String): InputStream? {
        val name = "seeds/${region.lowercase()}.json.gz"
        return try {
            GZIPInputStream(context.assets.open(name))
        } catch (_: Exception) {
            null
        }
    }

    override fun regions(): List<String> =
        try {
            context.assets.list("seeds")?.map { it.removeSuffix(".json.gz") } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
}
