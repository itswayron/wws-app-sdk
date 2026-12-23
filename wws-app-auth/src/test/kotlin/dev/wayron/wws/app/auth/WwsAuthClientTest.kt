package dev.wayron.wws.app.auth

import dev.wayron.wws.app.auth.client.WwsAuthClient
import dev.wayron.wws.app.auth.exception.WwsAccountLockedException
import dev.wayron.wws.app.auth.exception.WwsInvalidCredentialsException
import dev.wayron.wws.app.auth.exception.WwsPasswordPolicyException
import dev.wayron.wws.app.auth.model.InviteUserCommand
import dev.wayron.wws.app.auth.model.LoginResult
import dev.wayron.wws.app.auth.model.RegisterUserCommand
import dev.wayron.wws.app.auth.model.WwsUserStatus
import dev.wayron.wws.app.core.config.wwsAppConfig
import dev.wayron.wws.app.core.context.WwsAuthMode
import dev.wayron.wws.app.core.context.WwsUserContext
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.http.WwsClient
import dev.wayron.wws.app.core.http.WwsHttpMethod
import dev.wayron.wws.app.test.FakeWwsHttpTransport
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class WwsAuthClientTest {
    private val sampleUserId = UUID.fromString("11111111-2222-3333-4444-555555555555")

    private val sampleSessionJson =
        """
        {
          "accessToken": "access-jwt-123",
          "tokenType": "Bearer",
          "expiresIn": 3600,
          "refreshToken": "refresh-tok-456",
          "user": {
            "id": "$sampleUserId",
            "tenantId": "ten-1",
            "applicationId": "app-1",
            "email": "maria@wayron.dev",
            "name": "Maria",
            "status": "ACTIVE",
            "emailVerified": true,
            "roles": ["ADMIN"],
            "permissions": ["users:read"],
            "mfaEnabled": true,
            "createdAt": "2026-12-20T12:00:00Z"
          }
        }
        """.trimIndent()

    @Test
    fun `login returns LoginResult Authenticated on 200 and LoginResult MfaRequired on 401 MFA_REQUIRED`() {
        val transport = FakeWwsHttpTransport()
        val wwsClient = WwsClient(wwsAppConfig { apiKey = "wws_key" }, transport)
        val auth = WwsAuthClient(wwsClient)

        transport.enqueueJson(statusCode = 200, body = sampleSessionJson)
        val okResult = auth.login("maria@wayron.dev", "Secret123!")
        assertTrue(okResult is LoginResult.Authenticated)
        val authenticated = okResult as LoginResult.Authenticated
        assertEquals("access-jwt-123", authenticated.session.accessToken)
        assertEquals("Maria", authenticated.session.user.name)
        assertEquals(WwsAuthMode.ApplicationOnly, transport.lastRequest().scope.authMode)

        // When 2FA is active on WWS Auth, HTTP 401 MFA_REQUIRED is returned with mfaToken & expiresIn
        transport.enqueueJson(
            statusCode = 401,
            body =
                """
                {
                  "type": "MFA_REQUIRED",
                  "message": "Two-factor authentication code is required to complete login",
                  "status": 401,
                  "error": "Unauthorized",
                  "mfaToken": "mfa-temp-999",
                  "expiresIn": 300
                }
                """.trimIndent(),
        )
        val mfaResult = auth.login("maria@wayron.dev", "Secret123!")
        assertTrue(mfaResult is LoginResult.MfaRequired)
        val challenge = mfaResult as LoginResult.MfaRequired
        assertEquals("mfa-temp-999", challenge.mfaToken)
        assertEquals(300L, challenge.expiresInSeconds)

        // Verify challenge completes login
        transport.enqueueJson(statusCode = 200, body = sampleSessionJson)
        val verifiedSession = auth.mfa.verifyChallenge(challenge.mfaToken, "123456")
        assertEquals("refresh-tok-456", verifiedSession.refreshToken)
    }

    @Test
    fun `domain exceptions map ACCOUNT_LOCKED minutesRemaining, INVALID_CREDENTIALS, and PASSWORD_POLICY_VIOLATION`() {
        val transport = FakeWwsHttpTransport()
        val auth = WwsAuthClient(WwsClient(wwsAppConfig { apiKey = "wws_key" }, transport))

        transport.enqueueJson(
            statusCode = 423,
            body =
                """
                {
                  "type": "ACCOUNT_LOCKED",
                  "message": "Account locked. Try again in 14 minutes.",
                  "status": 423,
                  "error": "Locked",
                  "minutesRemaining": 14
                }
                """.trimIndent(),
        )
        val locked =
            assertThrows(WwsAccountLockedException::class.java) {
                auth.login("maria@wayron.dev", "wrong")
            }
        assertEquals(14L, locked.minutesRemaining)

        transport.enqueueJson(
            statusCode = 401,
            body = """{"type":"INVALID_CREDENTIALS","message":"Invalid email or password","status":401,"error":"Unauthorized"}""",
        )
        assertThrows(WwsInvalidCredentialsException::class.java) {
            auth.login("maria@wayron.dev", "wrong")
        }

        transport.enqueueJson(
            statusCode = 400,
            body =
                """
                {
                  "type": "PASSWORD_POLICY_VIOLATION",
                  "message": "Too short",
                  "status": 400,
                  "error": "Bad Request",
                  "details": ["Minimum 12 characters"]
                }
                """.trimIndent(),
        )
        val policyEx =
            assertThrows(WwsPasswordPolicyException::class.java) {
                auth.register(RegisterUserCommand("new@wayron.dev", "123"))
            }
        assertEquals(listOf("Minimum 12 characters"), policyEx.details)
    }

    @Test
    fun `contextual user operations propagate user token while admin and config operations force application scope`() =
        runTest {
            val transport = FakeWwsHttpTransport()
            val auth = WwsAuthClient(WwsClient(wwsAppConfig { apiKey = "wws_key" }, transport))

            val loggedInUser =
                WwsUserPrincipal(
                    userId = sampleUserId,
                    email = "maria@wayron.dev",
                    tenantId = "ten-1",
                    applicationId = "app-1",
                    rawAccessToken = "ctx-user-jwt-777",
                )

            WwsUserContext.withPrincipal(loggedInUser) {
                // 1. me.get() propagates contextual user token
                transport.onJson("auth", WwsHttpMethod.GET, "/v1/auth/me", responseBody = """{"id":"$sampleUserId","tenantId":"ten-1","applicationId":"app-1","email":"maria@wayron.dev","status":"ACTIVE"}""")
                val profile = auth.me.get()
                assertEquals("maria@wayron.dev", profile.email)
                assertEquals("ctx-user-jwt-777", transport.lastRequest().scope.resolveUserAccessToken())

                // 2. admin.users.list() automatically runs .asApplication() (does NOT leak end-user token as auth)
                transport.onJson(
                    "auth",
                    WwsHttpMethod.GET,
                    "/v1/auth/admin/users",
                    responseBody =
                        """
                        {
                          "content": [{"id":"$sampleUserId","tenantId":"ten-1","applicationId":"app-1","email":"maria@wayron.dev","status":"ACTIVE"}],
                          "page": 0,
                          "size": 20,
                          "totalElements": 1,
                          "totalPages": 1,
                          "isFirst": true,
                          "isLast": true
                        }
                        """.trimIndent(),
                )
                val page = auth.admin.users.list(search = "maria", status = WwsUserStatus.ACTIVE)
                assertEquals(1L, page.totalElements)
                assertNull(transport.lastRequest().scope.resolveUserAccessToken())
                assertEquals("maria", transport.lastRequest().queryParams["search"])

                // 3. Coroutine counterpart auth.co works identically
                transport.onJson(
                    "auth",
                    WwsHttpMethod.POST,
                    "/v1/auth/admin/users/invite",
                    statusCode = 201,
                    responseBody = """{"id":"$sampleUserId","email":"invited@wayron.dev","status":"PENDING_VERIFICATION","message":"Invite sent"}""",
                )
                val invited = auth.co.admin.users.invite(InviteUserCommand(email = "invited@wayron.dev"))
                assertEquals(WwsUserStatus.PENDING_VERIFICATION, invited.status)
            }
        }
}
