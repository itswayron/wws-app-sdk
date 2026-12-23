package dev.wayron.wws.app.spring

import dev.wayron.wws.app.auth.client.WwsAuthClient
import dev.wayron.wws.app.core.annotation.RequireWwsUser
import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.wwsAppConfig
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.http.WwsHttpMethod
import dev.wayron.wws.app.core.http.WwsHttpTransport
import dev.wayron.wws.app.core.jwt.WwsUserTokenVerifier
import dev.wayron.wws.app.spring.web.WwsSessionCookieManager
import dev.wayron.wws.app.test.FakeWwsHttpTransport
import dev.wayron.wws.app.test.WithMockWwsUser
import dev.wayron.wws.app.test.WwsAppTestJwtFactory
import dev.wayron.wws.app.test.withWwsUser
import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletResponse
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@SpringBootTest(classes = [WwsAppStarterIntegrationTest.TestApp::class])
@AutoConfigureMockMvc
class WwsAppStarterIntegrationTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var fakeTransport: FakeWwsHttpTransport

    @BeforeEach
    fun resetStubs() {
        fakeTransport.clear()
    }

    @Test
    fun `public endpoint resolves nullable WwsUserPrincipal as null when anonymous and populated when Bearer token sent`() {
        mockMvc
            .get("/test/public")
            .andExpect {
                status { isOk() }
                jsonPath("$.viewer") { value("anonymous") }
                header { exists("X-Request-Id") }
            }

        val validJwt =
            WwsAppTestJwtFactory.createUserToken(
                email = "ana@wayron.dev",
                tenantId = "ten-erp",
                applicationId = "app-erp",
            )

        mockMvc
            .get("/test/public") {
                header(HttpHeaders.AUTHORIZATION, "Bearer $validJwt")
            }.andExpect {
                status { isOk() }
                jsonPath("$.viewer") { value("ana@wayron.dev") }
            }
    }

    @Test
    fun `RequireWwsUser enforces authentication, roles, permissions, email verification, and MFA`() {
        mockMvc
            .get("/test/admin")
            .andExpect {
                status { isUnauthorized() }
                jsonPath("$.type") { value("UNAUTHORIZED_USER") }
            }

        val insufficientJwt =
            WwsAppTestJwtFactory.createUserToken(
                tenantId = "ten-erp",
                applicationId = "app-erp",
                roles = listOf("USER"),
                permissions = listOf("invoices:read"),
            )

        mockMvc
            .get("/test/admin") {
                header(HttpHeaders.AUTHORIZATION, "Bearer $insufficientJwt")
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.type") { value("FORBIDDEN_USER") }
            }

        val adminWithoutMfaJwt =
            WwsAppTestJwtFactory.createUserToken(
                email = "boss@wayron.dev",
                tenantId = "ten-erp",
                applicationId = "app-erp",
                roles = listOf("ADMIN"),
                permissions = listOf("invoices:write"),
                emailVerified = true,
                mfaEnabled = false,
            )

        mockMvc
            .get("/test/admin") {
                header(HttpHeaders.AUTHORIZATION, "Bearer $adminWithoutMfaJwt")
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.type") { value("MFA_REQUIRED_BY_POLICY") }
            }

        val adminJwt =
            WwsAppTestJwtFactory.createUserToken(
                email = "boss@wayron.dev",
                tenantId = "ten-erp",
                applicationId = "app-erp",
                roles = listOf("ADMIN"),
                permissions = listOf("invoices:write"),
                emailVerified = true,
                mfaEnabled = true,
            )

        mockMvc
            .get("/test/admin") {
                header(HttpHeaders.AUTHORIZATION, "Bearer $adminJwt")
            }.andExpect {
                status { isOk() }
                jsonPath("$.adminEmail") { value("boss@wayron.dev") }
            }
    }

    @Test
    fun `BFF HttpOnly cookie auto-refresh transparently rotates expired access cookie and propagates new token downstream`() {
        val userId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val expiredAccessJwt =
            WwsAppTestJwtFactory.createUserToken(
                userId = userId,
                email = "carlos@wayron.dev",
                tenantId = "ten-erp",
                applicationId = "app-erp",
                permissions = listOf("profile:read"),
                ttlSeconds = -120,
            )

        val freshAccessJwt =
            WwsAppTestJwtFactory.createUserToken(
                userId = userId,
                email = "carlos@wayron.dev",
                tenantId = "ten-erp",
                applicationId = "app-erp",
                permissions = listOf("profile:read"),
                ttlSeconds = 3600,
            )

        fakeTransport.onJson(
            serviceName = "auth",
            method = WwsHttpMethod.POST,
            path = "/v1/auth/refresh",
            responseBody =
                """
                {
                  "accessToken": "$freshAccessJwt",
                  "tokenType": "Bearer",
                  "expiresIn": 3600,
                  "refreshToken": "rotated-refresh-token-2",
                  "user": {
                    "id": "$userId",
                    "tenantId": "ten-erp",
                    "applicationId": "app-erp",
                    "email": "carlos@wayron.dev",
                    "name": "Carlos",
                    "status": "ACTIVE",
                    "emailVerified": true,
                    "roles": ["USER"],
                    "permissions": ["profile:read"],
                    "mfaEnabled": false
                  }
                }
                """.trimIndent(),
        )

        fakeTransport.onJson(
            serviceName = "auth",
            method = WwsHttpMethod.GET,
            path = "/v1/auth/me",
            responseBody =
                """
                {
                  "id": "$userId",
                  "tenantId": "ten-erp",
                  "applicationId": "app-erp",
                  "email": "carlos@wayron.dev",
                  "name": "Carlos Rotated",
                  "status": "ACTIVE",
                  "emailVerified": true
                }
                """.trimIndent(),
        )

        val mvcResult =
            mockMvc
                .get("/test/profile-proxy") {
                    cookie(
                        Cookie("erp_access_token", expiredAccessJwt),
                        Cookie("erp_refresh_token", "valid-refresh-token-1"),
                    )
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.upstreamName") { value("Carlos Rotated") }
                }.andReturn()

        val setCookies = mvcResult.response.getHeaders(HttpHeaders.SET_COOKIE)
        assertEquals(2, setCookies.size)
        org.hamcrest.MatcherAssert.assertThat(setCookies[0], containsString("erp_access_token=$freshAccessJwt"))
        org.hamcrest.MatcherAssert.assertThat(setCookies[0], containsString("HttpOnly"))
        org.hamcrest.MatcherAssert.assertThat(setCookies[1], containsString("erp_refresh_token=rotated-refresh-token-2"))

        // Verify downstream /v1/auth/me received the freshly rotated JWT, NOT the expired one!
        val meExchange = fakeTransport.capturedExchanges.last { it.request.path == "/v1/auth/me" }
        assertEquals(freshAccessJwt, meExchange.resolvedUserAccessToken)
    }

    @Test
    fun `when cookie auto-refresh fails, dead cookies are cleared and 401 TOKEN_EXPIRED is returned`() {
        val expiredAccessJwt =
            WwsAppTestJwtFactory.createUserToken(
                tenantId = "ten-erp",
                applicationId = "app-erp",
                ttlSeconds = -120,
            )

        fakeTransport.onJson(
            serviceName = "auth",
            method = WwsHttpMethod.POST,
            path = "/v1/auth/refresh",
            statusCode = 401,
            responseBody = """{"type":"INVALID_TOKEN","message":"Refresh token revoked","status":401,"error":"Unauthorized"}""",
        )

        val result =
            mockMvc
                .get("/test/profile-proxy") {
                    cookie(
                        Cookie("erp_access_token", expiredAccessJwt),
                        Cookie("erp_refresh_token", "revoked-refresh-token"),
                    )
                }.andExpect {
                    status { isUnauthorized() }
                    jsonPath("$.type") { value("TOKEN_EXPIRED") }
                }.andReturn()

        val setCookies = result.response.getHeaders(HttpHeaders.SET_COOKIE)
        assertEquals(2, setCookies.size)
        org.hamcrest.MatcherAssert.assertThat(setCookies[0], containsString("Max-Age=0"))
        org.hamcrest.MatcherAssert.assertThat(setCookies[1], containsString("Max-Age=0"))
    }

    @Test
    fun `MockMvc withWwsUser DSL and WithMockWwsUser annotation work without real JWTs`() {
        mockMvc
            .get("/test/admin") {
                withWwsUser(
                    email = "mockmvc@wayron.dev",
                    roles = listOf("ADMIN"),
                    permissions = listOf("invoices:write"),
                    emailVerified = true,
                    mfaEnabled = true,
                )
            }.andExpect {
                status { isOk() }
                jsonPath("$.adminEmail") { value("mockmvc@wayron.dev") }
            }
    }

    @Test
    @WithMockWwsUser(
        email = "annotation@wayron.dev",
        roles = ["ADMIN"],
        permissions = ["invoices:write"],
        emailVerified = true,
        mfaEnabled = true,
    )
    fun `WithMockWwsUser annotation populates WwsUserPrincipal seamlessly`() {
        mockMvc
            .get("/test/admin")
            .andExpect {
                status { isOk() }
                jsonPath("$.adminEmail") { value("annotation@wayron.dev") }
            }
    }

    @SpringBootApplication
    class TestApp {
        @Bean
        fun wwsAppConfig(): WwsAppConfig =
            wwsAppConfig {
                apiKey = "wws_starter_test_key"
                applicationId = "app-erp"
                tenantId = "ten-erp"
                baseDomain = "wws.local"
                userAuth {
                    clockSkewSeconds = 0
                }
                session {
                    bearerHeaderEnabled = true
                    cookies {
                        enabled = true
                        autoRefresh = true
                        accessCookieName = "erp_access_token"
                        refreshCookieName = "erp_refresh_token"
                    }
                }
            }

        @Bean
        @Primary
        fun fakeWwsTransport(): FakeWwsHttpTransport = FakeWwsHttpTransport()

        @Bean
        fun wwsHttpTransport(fake: FakeWwsHttpTransport): WwsHttpTransport = fake

        @Bean
        fun testUserTokenVerifier(config: WwsAppConfig): WwsUserTokenVerifier =
            WwsAppTestJwtFactory.userTokenVerifier(config)

        @RestController
        @RequestMapping("/test")
        class SampleController(
            private val wwsAuth: WwsAuthClient,
            private val cookieManager: WwsSessionCookieManager,
        ) {
            @GetMapping("/public")
            fun publicEndpoint(user: WwsUserPrincipal?): Map<String, String> =
                mapOf("viewer" to (user?.email ?: "anonymous"))

            @GetMapping("/admin")
            @RequireWwsUser(
                roles = ["ADMIN"],
                permissions = ["invoices:write"],
                requireEmailVerified = true,
                requireMfa = true,
            )
            fun adminEndpoint(user: WwsUserPrincipal): Map<String, String> =
                mapOf("adminEmail" to user.email)

            @GetMapping("/profile-proxy")
            @RequireWwsUser
            fun profileProxy(user: WwsUserPrincipal): Map<String, Any?> {
                val upstream = wwsAuth.me.get()
                return mapOf("localEmail" to user.email, "upstreamName" to upstream.name)
            }

            @PostMapping("/logout")
            fun logout(response: HttpServletResponse) {
                cookieManager.clearSessionCookies(response)
            }
        }
    }
}
