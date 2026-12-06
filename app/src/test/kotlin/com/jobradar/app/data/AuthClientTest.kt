package com.jobradar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthClientTest {

    @Test
    fun `successful login returns access, refresh and user id`() {
        val result = AuthClient.parseAuthResponse(
            200,
            """{"user_id":"u-1","access_token":"access-1","refresh_token":"refresh-1"}""",
        )
        assertTrue(result is AuthResult.Success)
        val success = result as AuthResult.Success
        assertEquals("access-1", success.accessToken)
        assertEquals("refresh-1", success.refreshToken)
        assertEquals("u-1", success.userId)
    }

    @Test
    fun `register response without a refresh token still succeeds`() {
        val result = AuthClient.parseAuthResponse(201, """{"access_token":"access-2","user_id":"u-2"}""")
        assertTrue(result is AuthResult.Success)
        val success = result as AuthResult.Success
        assertEquals("access-2", success.accessToken)
        assertEquals("", success.refreshToken)
    }

    @Test
    fun `tokens are trimmed of surrounding whitespace`() {
        val result = AuthClient.parseAuthResponse(200, """{"access_token":"  access-3  ","user_id":" u-3 "}""")
        assertTrue(result is AuthResult.Success)
        val success = result as AuthResult.Success
        assertEquals("access-3", success.accessToken)
        assertEquals("u-3", success.userId)
    }

    @Test
    fun `missing access token is a failure`() {
        val result = AuthClient.parseAuthResponse(200, """{"user_id":"u-1","refresh_token":"refresh-1"}""")
        assertEquals(AuthResult.Failure("Backend did not return an access token."), result)
    }

    @Test
    fun `server detail is surfaced on an error status`() {
        val result = AuthClient.parseAuthResponse(401, """{"detail":"invalid credentials"}""")
        assertEquals(AuthResult.Failure("invalid credentials"), result)
    }

    @Test
    fun `unreadable error body falls back to the status code`() {
        val result = AuthClient.parseAuthResponse(502, "<html>bad gateway</html>")
        assertEquals(AuthResult.Failure("Authentication failed (HTTP 502)."), result)
    }

    @Test
    fun `unreadable success body is a failure, never a success`() {
        val result = AuthClient.parseAuthResponse(200, "not json")
        assertEquals(AuthResult.Failure("Backend returned an unreadable response."), result)
    }
}
