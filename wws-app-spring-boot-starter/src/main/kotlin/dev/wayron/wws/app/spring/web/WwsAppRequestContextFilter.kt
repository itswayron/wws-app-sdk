package dev.wayron.wws.app.spring.web

import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.context.WwsRequestMetadata
import dev.wayron.wws.app.core.context.WwsRequestMetadataContext
import dev.wayron.wws.app.core.context.WwsUserContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.web.filter.OncePerRequestFilter

class WwsAppRequestContextFilter(
    private val config: WwsAppConfig,
) : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(WwsAppRequestContextFilter::class.java)

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val startNanos = System.nanoTime()
        val requestId =
            request.getHeader(HEADER_REQUEST_ID)?.takeIf { it.isNotBlank() }
                ?: WwsRequestMetadataContext.generateCorrelationId()

        val clientIp =
            request
                .getHeader("X-Forwarded-For")
                ?.substringBefore(',')
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: request.remoteAddr

        val userAgent = request.getHeader("User-Agent")?.takeIf { it.isNotBlank() }

        request.setAttribute(ATTR_REQUEST_ID, requestId)
        response.setHeader(HEADER_REQUEST_ID, requestId)
        MDC.put(MDC_REQUEST_ID, requestId)

        WwsRequestMetadataContext.set(
            WwsRequestMetadata(
                correlationId = requestId,
                clientIp = clientIp,
                clientUserAgent = userAgent,
            ),
        )

        try {
            filterChain.doFilter(request, response)
        } finally {
            val shouldLog =
                config.observability.requestLoggingEnabled &&
                    config.observability.excludedPaths.none { request.requestURI.startsWith(it) }
            if (shouldLog) {
                val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000.0
                val userId = WwsUserContext.get()?.userId?.toString() ?: "anonymous"
                log.info(
                    "HTTP {} {} -> {} ({} ms) [reqId={}, user={}]",
                    request.method,
                    request.requestURI,
                    response.status,
                    String.format("%.2f", elapsedMillis),
                    requestId,
                    userId,
                )
            }
            WwsUserContext.clear()
            WwsRequestMetadataContext.clear()
            MDC.remove(MDC_REQUEST_ID)
            MDC.remove(MDC_USER_ID)
        }
    }

    companion object {
        const val HEADER_REQUEST_ID = "X-Request-Id"
        const val ATTR_REQUEST_ID = "WWS_APP_REQUEST_ID"
        const val MDC_REQUEST_ID = "requestId"
        const val MDC_USER_ID = "wwsUserId"
    }
}
