package dev.wayron.wws.app.test

import dev.wayron.wws.app.core.context.WwsUserContext
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.spring.security.WwsUserAuthenticationToken
import dev.wayron.wws.app.spring.web.WwsAppAuthenticationFilter
import dev.wayron.wws.app.spring.web.WwsAppAuthorizationInterceptor
import dev.wayron.wws.app.spring.web.WwsAppExceptionHandler
import dev.wayron.wws.app.spring.web.WwsUserPrincipalArgumentResolver
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.test.context.support.WithSecurityContext
import org.springframework.security.test.context.support.WithSecurityContextFactory
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import java.util.UUID

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@WithSecurityContext(factory = WithMockWwsUserSecurityContextFactory::class)
annotation class WithMockWwsUser(
    val userId: String = "00000000-0000-0000-0000-000000000001",
    val email: String = "user@wayron.dev",
    val tenantId: String = "test-tenant",
    val applicationId: String = "test-app",
    val name: String = "Test User",
    val roles: Array<String> = [],
    val permissions: Array<String> = [],
    val emailVerified: Boolean = true,
    val mfaEnabled: Boolean = false,
    val accessToken: String = "mock-wws-access-token",
)

class WithMockWwsUserSecurityContextFactory : WithSecurityContextFactory<WithMockWwsUser> {
    override fun createSecurityContext(annotation: WithMockWwsUser): SecurityContext {
        val principal =
            WwsUserPrincipal(
                userId = UUID.fromString(annotation.userId),
                email = annotation.email,
                tenantId = annotation.tenantId,
                applicationId = annotation.applicationId,
                displayName = annotation.name.ifBlank { null },
                roles = annotation.roles.toList(),
                permissions = annotation.permissions.toList(),
                emailVerified = annotation.emailVerified,
                mfaEnabled = annotation.mfaEnabled,
                rawAccessToken = annotation.accessToken,
            )
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = WwsUserAuthenticationToken(principal)
        return context
    }
}

fun wwsUser(
    userId: UUID = UUID.randomUUID(),
    email: String = "user@wayron.dev",
    tenantId: String = "test-tenant",
    applicationId: String = "test-app",
    name: String? = "Test User",
    roles: List<String> = emptyList(),
    permissions: List<String> = emptyList(),
    emailVerified: Boolean = true,
    mfaEnabled: Boolean = false,
    sessionId: UUID? = null,
    rawAccessToken: String? = "mock-wws-access-token",
): RequestPostProcessor {
    val principal =
        WwsUserPrincipal(
            userId = userId,
            email = email,
            tenantId = tenantId,
            applicationId = applicationId,
            displayName = name,
            roles = roles,
            permissions = permissions,
            emailVerified = emailVerified,
            mfaEnabled = mfaEnabled,
            sessionId = sessionId,
            rawAccessToken = rawAccessToken,
        )
    return wwsUser(principal)
}

fun wwsUser(principal: WwsUserPrincipal): RequestPostProcessor =
    RequestPostProcessor { request: MockHttpServletRequest ->
        request.setAttribute(WwsAppAuthenticationFilter.ATTR_TEST_WWS_USER_PRINCIPAL, principal)
        request.userPrincipal = principal
        WwsUserContext.set(principal)
        val auth = WwsUserAuthenticationToken(principal)
        SecurityContextHolder.getContext().authentication = auth
        SecurityMockMvcRequestPostProcessors.authentication(auth).postProcessRequest(request)
    }

fun MockHttpServletRequestDsl.withWwsUser(
    userId: UUID = UUID.randomUUID(),
    email: String = "user@wayron.dev",
    tenantId: String = "test-tenant",
    applicationId: String = "test-app",
    name: String? = "Test User",
    roles: List<String> = emptyList(),
    permissions: List<String> = emptyList(),
    emailVerified: Boolean = true,
    mfaEnabled: Boolean = false,
    sessionId: UUID? = null,
    rawAccessToken: String? = "mock-wws-access-token",
) {
    with(
        wwsUser(
            userId = userId,
            email = email,
            tenantId = tenantId,
            applicationId = applicationId,
            name = name,
            roles = roles,
            permissions = permissions,
            emailVerified = emailVerified,
            mfaEnabled = mfaEnabled,
            sessionId = sessionId,
            rawAccessToken = rawAccessToken,
        ),
    )
}

object WwsAppStandaloneMockMvc {
    fun builder(vararg controllers: Any): StandaloneMockMvcBuilder =
        MockMvcBuilders
            .standaloneSetup(*controllers)
            .addInterceptors(WwsAppAuthorizationInterceptor())
            .setCustomArgumentResolvers(WwsUserPrincipalArgumentResolver())
            .setControllerAdvice(WwsAppExceptionHandler())

    fun build(vararg controllers: Any): MockMvc = builder(*controllers).build()
}

inline fun <T> withTestWwsUser(
    userId: UUID = UUID.randomUUID(),
    email: String = "user@wayron.dev",
    tenantId: String = "test-tenant",
    applicationId: String = "test-app",
    name: String? = "Test User",
    roles: List<String> = emptyList(),
    permissions: List<String> = emptyList(),
    emailVerified: Boolean = true,
    mfaEnabled: Boolean = false,
    sessionId: UUID? = null,
    rawAccessToken: String? = "mock-wws-access-token",
    block: (WwsUserPrincipal) -> T,
): T {
    val principal =
        WwsUserPrincipal(
            userId = userId,
            email = email,
            tenantId = tenantId,
            applicationId = applicationId,
            displayName = name,
            roles = roles,
            permissions = permissions,
            emailVerified = emailVerified,
            mfaEnabled = mfaEnabled,
            sessionId = sessionId,
            rawAccessToken = rawAccessToken,
        )
    val previousSecurityCtx = SecurityContextHolder.getContext()
    return try {
        val tempCtx = SecurityContextHolder.createEmptyContext()
        tempCtx.authentication = WwsUserAuthenticationToken(principal)
        SecurityContextHolder.setContext(tempCtx)
        WwsUserContext.withPrincipal(principal) {
            block(principal)
        }
    } finally {
        SecurityContextHolder.setContext(previousSecurityCtx)
    }
}
