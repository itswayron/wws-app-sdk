package dev.wayron.wws.app.spring.web

import dev.wayron.wws.app.auth.model.WwsAuthSession
import dev.wayron.wws.app.core.config.WwsAppConfig
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import java.time.Duration

class WwsSessionCookieManager(
    private val config: WwsAppConfig,
) {
    private val cookieCfg: WwsAppConfig.SessionConfig.CookieConfig
        get() = config.session.cookies

    fun writeSessionCookies(
        response: HttpServletResponse,
        session: WwsAuthSession,
        isSecureRequest: Boolean = false,
    ) {
        val secureFlag = resolveSecureFlag(isSecureRequest)
        val accessTtl = cookieCfg.accessMaxAgeSeconds ?: session.expiresIn.coerceAtLeast(1L)
        val refreshTtl = cookieCfg.refreshMaxAgeSeconds.coerceAtLeast(1L)

        val accessCookie =
            buildCookie(
                name = cookieCfg.accessCookieName,
                value = session.accessToken,
                maxAgeSeconds = accessTtl,
                secure = secureFlag,
            )

        val refreshCookie =
            buildCookie(
                name = cookieCfg.refreshCookieName,
                value = session.refreshToken,
                maxAgeSeconds = refreshTtl,
                secure = secureFlag,
            )

        response.addHeader(HttpHeaders.SET_COOKIE, accessCookie.toString())
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie.toString())
    }

    fun clearSessionCookies(
        response: HttpServletResponse,
        isSecureRequest: Boolean = false,
    ) {
        val secureFlag = resolveSecureFlag(isSecureRequest)
        val clearAccess =
            buildCookie(
                name = cookieCfg.accessCookieName,
                value = "",
                maxAgeSeconds = 0L,
                secure = secureFlag,
            )
        val clearRefresh =
            buildCookie(
                name = cookieCfg.refreshCookieName,
                value = "",
                maxAgeSeconds = 0L,
                secure = secureFlag,
            )
        response.addHeader(HttpHeaders.SET_COOKIE, clearAccess.toString())
        response.addHeader(HttpHeaders.SET_COOKIE, clearRefresh.toString())
    }

    fun extractAccessTokenCookie(request: HttpServletRequest): String? =
        findCookieValue(request, cookieCfg.accessCookieName)

    fun extractRefreshTokenCookie(request: HttpServletRequest): String? =
        findCookieValue(request, cookieCfg.refreshCookieName)

    private fun findCookieValue(
        request: HttpServletRequest,
        cookieName: String,
    ): String? =
        request.cookies
            ?.firstOrNull { it.name == cookieName }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?.trim()

    private fun resolveSecureFlag(isSecureRequest: Boolean): Boolean =
        cookieCfg.secure ?: (isSecureRequest || config.scheme.equals("https", ignoreCase = true))

    private fun buildCookie(
        name: String,
        value: String,
        maxAgeSeconds: Long,
        secure: Boolean,
    ): ResponseCookie {
        val builder =
            ResponseCookie
                .from(name, value)
                .httpOnly(true)
                .secure(secure)
                .path(cookieCfg.path)
                .sameSite(cookieCfg.sameSite)
                .maxAge(Duration.ofSeconds(maxAgeSeconds))

        cookieCfg.domain?.takeIf { it.isNotBlank() }?.let { builder.domain(it) }
        return builder.build()
    }
}
