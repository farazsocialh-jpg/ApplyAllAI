package com.jobradar.app.data

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OpenAPI v1 <-> Android client contract test (Ktor-style contract guard).
 * Ensures Android client endpoint paths exist in the backend v1 OpenAPI snapshot.
 */
class OpenApiKtorContractTest {

    private val required = listOf(
        "POST /api/v1/auth/register",
        "POST /api/v1/auth/login",
        "POST /api/v1/auth/refresh",
        "POST /api/v1/outbox/replay",
        "GET /api/v1/radar/feed",
        "POST /api/v1/discovery/scan",
        "POST /api/v1/profiles/import",
        "POST /api/v1/cv/parse",
        "POST /api/v1/billing/verify-play",
    )

    @Test
    fun `android endpoints are present in openapi v1 contract snapshot`() {
        val text = this::class.java.classLoader!!
            .getResource("contracts/android_openapi_contract_snapshot.json")!!
            .readText()
        val missing = required.filterNot { entry ->
            val parts = entry.split(" ")
            val method = parts[0].lowercase()
            val path = parts[1]
            text.contains("\"${method.uppercase()}\"") && text.contains("\"$path\"")
        }
        assertTrue("Missing OpenAPI contract entries: $missing", missing.isEmpty())
    }
}
