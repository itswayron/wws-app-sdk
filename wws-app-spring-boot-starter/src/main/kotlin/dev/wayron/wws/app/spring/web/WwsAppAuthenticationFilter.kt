package dev.wayron.wws.app.spring.web

import dev.wayron.wws.app.auth.client.WwsAuthClient
import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.context.WwsUserContext
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.exception.WwsLocalAuthException
import dev.wayron.wws.app.core.exception.WwsTokenExpiredException
import dev.wayron.wws.app.core.exception.WwsUnauthorizedUserException
import dev.wayron.wws.app.core.jwt.WwsUserTokenVerifier
import dev.wayron.wws.app.spring.security.SpringSecurityBridge
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.web.filter.OncePerRequestFilter

class WwsAppAuthenticationFilter(
    private val config: WwsAppConfig,
    private val userTokenVerifier: WwsUserTokenVerifier,
    private val cookieManager: WwsSessionCookieManager,
    private val authClientProvider: () -> WwsAuthClient?,
) : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(WwsAppAuthenticationFilter::class.java)

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        if (!config.userAuth.enabled || request.method.equals("OPTIONS", ignoreCase = true)) {
            return true
        }
        val path = request.requestURI
        return config.observability.excludedPaths.any { excluded -> path.startsWith(excluded) } ||
            path.contains("/.well-known/")
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        // 1. Pre-injected test principal from MockMvc RequestPostProcessor
        val testPrincipal = request.getAttribute(ATTR_TEST_WWS_USER_PRINCIPAL) as? WwsUserPrincipal
        if (testPrincipal != null) {
            bindAuthenticatedUser(testPrincipal)
            filterChain.doFilter(request, response)
            return
        }

        // 2. Pre-injected @WithMockWwsUser from Spring SecurityContextHolder
        val existingSecurityPrincipal = SpringSecurityBridge.currentPrincipalOrNull()
        if (existingSecurityPrincipal != null && WwsUserContext.get() == null) {
            WwsUserContext.set(existingSecurityPrincipal)
            MDC.put(WwsAppRequestContextFilter.MDC_USER_ID, existingSecurityPrincipal.userId.toString())
            filterChain.doFilter(request, response)
            return
        }

        // 3. Priority 1: Authorization: Bearer <token> header
        val bearerHeader =
            if (config.session.bearerHeaderEnabled) {
                request
                    .getHeader(HEADER_AUTHORIZATION)
                    ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
                    ?.substring(7)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            } else {
                null
            }

        if (bearerHeader != null) {
            try {
                val principal = userTokenVerifier.verify(bearerHeader)
                bindAuthenticatedUser(principal)
            } catch (authEx: WwsLocalAuthException) {
                log.debug("Bearer JWT verification failed: {}", authEx.apiMessage)
                request.setAttribute(ATTR_WWS_USER_AUTH_ERROR, authEx)
            } catch (ex: Exception) {
                log.debug("Unexpected error verifying Bearer JWT: {}", ex.message)
                request.setAttribute(ATTR_WWS_USER_AUTH_ERROR, WwsUnauthorizedUserException("Invalid access token"))
            }
            filterChain.doFilter(request, response)
            return
        }

        // 4. Priority 2: HttpOnly Session Cookies (with transparent Auto-Refresh!)
        if (config.session.cookies.enabled) {
            val accessCookie = cookieManager.extractAccessTokenCookie(request)
            val refreshCookie = cookieManager.extractRefreshTokenCookie(request)

            if (accessCookie != null) {
                try {
                    val principal = userTokenVerifier.verify(accessCookie)
                    bindAuthenticatedUser(principal)
                } catch (expiredEx: WwsTokenExpiredException) {
                    if (config.session.cookies.autoRefresh && refreshCookie != null) {
                        attemptTransparentCookieRefresh(request, response, refreshCookie, expiredEx)
                    } else {
                        request.setAttribute(ATTR_WWS_USER_AUTH_ERROR, expiredEx)
                    }
                } catch (authEx: WwsLocalAuthException) {
                    log.debug("Cookie access token invalid ({}): clearing session cookies", authEx.errorCode)
                    cookieManager.clearSessionCookies(response, request.isSecure)
                    request.setAttribute(ATTR_WWS_USER_AUTH_ERROR, authEx)
                }
            } else if (refreshCookie != null && config.session.cookies.autoRefresh) {
                // Access token cookie expired & was dropped by browser, while refresh cookie is still valid
                attemptTransparentCookieRefresh(
                    request = request,
                    response = response,
                    refreshToken = refreshCookie,
                    fallbackError = WwsTokenExpiredException(),
                )
            }
        }

        filterChain.doFilter(request, response)
    }

    private fun attemptTransparentCookieRefresh(
        request: HttpServletRequest,
        response: HttpServletResponse,
        refreshToken: String,
        fallbackError: WwsLocalAuthException,
    ) {
        val authClient = authClientProvider()
        if (authClient == null) {
            request.setAttribute(ATTR_WWS_USER_AUTH_ERROR, fallbackError)
            return
        }

        try {
            val clientIp =
                request
                    .getHeader("X-Forwarded-For")
                    ?.substringBefore(',')
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: request.remoteAddr
            val userAgent = request.getHeader("User-Agent")?.takeIf { it.isNotBlank() }

            val rotatedSession =
                authClient
                    .withClientInfo(clientIp = clientIp, userAgent = userAgent)
                    .refresh(refreshToken)

            val refreshedPrincipal = userTokenVerifier.verify(rotatedSession.accessToken)
            cookieManager.writeSessionCookies(response, rotatedSession, request.isSecure)
            bindAuthenticatedUser(refreshedPrincipal)
            request.setAttribute(ATTR_SESSION_AUTO_REFRESHED, true)
            log.debug("Transparently refreshed and rotated HttpOnly session cookies for user={}", refreshedPrincipal.userId)
        } catch (ex: Exception) {
            log.debug("Transparent session auto-refresh failed ({}): clearing session cookies", ex.message)
            cookieManager.clearSessionCookies(response, request.isSecure)
            request.setAttribute(ATTR_WWS_USER_AUTH_ERROR, fallbackError)
        }
    }

    private fun bindAuthenticatedUser(principal: WwsUserPrincipal) {
        WwsUserContext.set(principal)
        MDC.put(WwsAppRequestContextFilter.MDC_USER_ID, principal.userId.toString())
        SpringSecurityBridge.bindPrincipal(principal)
    }

    companion object {
        const val HEADER_AUTHORIZATION = "Authorization"
        const val ATTR_WWS_USER_AUTH_ERROR = "WWS_APP_USER_AUTH_ERROR"
        const val ATTR_TEST_WWS_USER_PRINCIPAL = "WWS_APP_TEST_USER_PRINCIPAL"
        const val ATTR_SESSION_AUTO_REFRESHED = "WWS_APP_SESSION_AUTO_REFRESHED"
    }
}
