package dev.wayron.wws.app.spring.properties

import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.wwsAppConfig
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "wws.app")
class WwsAppProperties {
    var apiKey: String? = null
    var applicationId: String? = null
    var tenantId: String? = null
    var baseDomain: String? = null
    var scheme: String? = null
    var ingressUri: String? = null
    var http: HttpProps = HttpProps()
    var userAuth: UserAuthProps = UserAuthProps()
    var session: SessionProps = SessionProps()
    var cors: CorsProps = CorsProps()
    var observability: ObservabilityProps = ObservabilityProps()

    class HttpProps {
        var connectTimeoutMillis: Long = 3_000L
        var readTimeoutMillis: Long = 10_000L
        var maxRetries: Int = 2
        var initialBackoffMillis: Long = 150L
        var maxBackoffMillis: Long = 2_000L
    }

    class UserAuthProps {
        var enabled: Boolean = true
        var jwksUrl: String? = null
        var expectedIssuer: String = "wws-auth"
        var enforceApplicationMatch: Boolean = true
        var enforceTenantMatch: Boolean = true
        var clockSkewSeconds: Long = 30L
    }

    class SessionProps {
        var bearerHeaderEnabled: Boolean = true
        var cookies: CookieProps = CookieProps()

        class CookieProps {
            var enabled: Boolean = false
            var autoRefresh: Boolean = true
            var accessCookieName: String = "wws_access_token"
            var refreshCookieName: String = "wws_refresh_token"
            var domain: String? = null
            var path: String = "/"
            var sameSite: String = "Lax"
            var secure: Boolean? = null
            var accessMaxAgeSeconds: Long? = null
            var refreshMaxAgeSeconds: Long = 30L * 24 * 3600
        }
    }

    class CorsProps {
        var enabled: Boolean = true
        var allowedOrigins: List<String> =
            listOf(
                "http://localhost:3000",
                "http://localhost:3001",
                "http://localhost:5173",
                "http://127.0.0.1:3000",
                "http://127.0.0.1:3001",
                "http://127.0.0.1:5173",
            )
        var allowedMethods: List<String> = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        var allowedHeaders: List<String> = listOf("*")
        var allowCredentials: Boolean = true
        var maxAgeSeconds: Long = 3600L
    }

    class ObservabilityProps {
        var requestLoggingEnabled: Boolean = true
        var exceptionHandlerEnabled: Boolean = true
        var excludedPaths: List<String> =
            listOf(
                "/actuator",
                "/v3/api-docs",
                "/swagger-ui",
                "/.well-known",
            )
    }

    fun toAppConfig(): WwsAppConfig {
        val props = this
        return wwsAppConfig {
            props.apiKey?.takeIf { it.isNotBlank() }?.let { apiKey = it }
            props.applicationId?.takeIf { it.isNotBlank() }?.let { applicationId = it }
            props.tenantId?.takeIf { it.isNotBlank() }?.let { tenantId = it }
            props.baseDomain?.takeIf { it.isNotBlank() }?.let { baseDomain = it }
            props.scheme?.takeIf { it.isNotBlank() }?.let { scheme = it }
            props.ingressUri?.takeIf { it.isNotBlank() }?.let { ingressUri = it }

            http {
                connectTimeoutMillis = props.http.connectTimeoutMillis
                readTimeoutMillis = props.http.readTimeoutMillis
                maxRetries = props.http.maxRetries
                initialBackoffMillis = props.http.initialBackoffMillis
                maxBackoffMillis = props.http.maxBackoffMillis
            }

            userAuth {
                enabled = props.userAuth.enabled
                props.userAuth.jwksUrl?.takeIf { it.isNotBlank() }?.let { jwksUrl = it }
                expectedIssuer = props.userAuth.expectedIssuer
                enforceApplicationMatch = props.userAuth.enforceApplicationMatch
                enforceTenantMatch = props.userAuth.enforceTenantMatch
                clockSkewSeconds = props.userAuth.clockSkewSeconds
            }

            session {
                bearerHeaderEnabled = props.session.bearerHeaderEnabled
                cookies {
                    enabled = props.session.cookies.enabled
                    autoRefresh = props.session.cookies.autoRefresh
                    accessCookieName = props.session.cookies.accessCookieName
                    refreshCookieName = props.session.cookies.refreshCookieName
                    domain = props.session.cookies.domain
                    path = props.session.cookies.path
                    sameSite = props.session.cookies.sameSite
                    secure = props.session.cookies.secure
                    accessMaxAgeSeconds = props.session.cookies.accessMaxAgeSeconds
                    refreshMaxAgeSeconds = props.session.cookies.refreshMaxAgeSeconds
                }
            }

            cors {
                enabled = props.cors.enabled
                allowedOrigins = props.cors.allowedOrigins
                allowedMethods = props.cors.allowedMethods
                allowedHeaders = props.cors.allowedHeaders
                allowCredentials = props.cors.allowCredentials
                maxAgeSeconds = props.cors.maxAgeSeconds
            }

            observability {
                requestLoggingEnabled = props.observability.requestLoggingEnabled
                exceptionHandlerEnabled = props.observability.exceptionHandlerEnabled
                excludedPaths = props.observability.excludedPaths
            }
        }
    }
}
