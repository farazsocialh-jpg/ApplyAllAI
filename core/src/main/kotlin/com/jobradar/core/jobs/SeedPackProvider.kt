package com.jobradar.core.jobs

import java.io.InputStream

interface SeedPackProvider {
    fun open(region: String): InputStream?
    fun regions(): List<String> = listOf("usa", "germany", "india", "remote", "qatar")
}
