package dev.wayron.wws.app.core.config

@DslMarker
annotation class WwsAppConfigDsl

data class WwsAppConfig(
    val apiKey: String? = envOrNull("WWS_APPLICATION_KEY"),
    val applicationId: String? = envOrNull("WWS_APPLICATION_ID"),
    val tenantId: String? = envOrNull("WWS_TENANT_ID"),
    val baseDomain: String = env("WWS_BASE_DOMAIN", "wws.local"),
    val scheme: String = envOrNull("WWS_SCHEME") ?: defaultSchemeFor(baseDomain),
    val ingressUri: String? = envOrNull("WWS_INGRESS_URI"),
    val serviceOverrides: Map<String, ServiceEndpointOverride> = emptyMap(),
    val http: HttpConfig = HttpConfig(),
    val userAuth: UserAuthConfig = UserAuthConfig(),
    val session: SessionConfig = SessionConfig(),
    val cors: CorsConfig = CorsConfig(),
    val observability: ObservabilityConfig = ObservabilityConfig(),
) {
    data class ServiceEndpointOverride(
        val baseUri: String? = null,
        val externalHost: String? = null,
        val grpcHost: String? = null,
        val grpcPort: Int? = null,
        val grpcPlaintext: Boolean? = null,
    )

    data class HttpConfig(
        val connectTimeoutMillis: Long = 3_000L,
        val readTimeoutMillis: Long = 10_000L,
        val maxRetries: Int = 2,
        val initialBackoffMillis: Long = 150L,
        val maxBackoffMillis: Long = 2_000L,
        val maxTotalConnections: Int = 128,
        val maxConnectionsPerRoute: Int = 32,
    )

    data class UserAuthConfig(
        val enabled: Boolean = true,
        val jwksUrl: String? = envOrNull("WWS_AUTH_JWKS_URL"),
        val expectedIssuer: String = env("WWS_AUTH_EXPECTED_ISSUER", "wws-auth"),
        val enforceApplicationMatch: Boolean = true,
        val enforceTenantMatch: Boolean = true,
        val clockSkewSeconds: Long = 30L,
        val jwksCacheTtlMillis: Long = 5 * 60 * 1000L,
        val jwksRefreshCooldownMillis: Long = 10_000L,
    )

    data class SessionConfig(
        val bearerHeaderEnabled: Boolean = true,
        val cookies: CookieConfig = CookieConfig(),
    ) {
        data class CookieConfig(
            val enabled: Boolean = false,
            val autoRefresh: Boolean = true,
            val accessCookieName: String = "wws_access_token",
            val refreshCookieName: String = "wws_refresh_token",
            val domain: String? = null,
            val path: String = "/",
            val sameSite: String = "Lax",
            val secure: Boolean? = null,
            val accessMaxAgeSeconds: Long? = null,
            val refreshMaxAgeSeconds: Long = 30L * 24 * 3600,
        )
    }

    data class CorsConfig(
        val enabled: Boolean = true,
        val allowedOrigins: List<String> =
            envOrNull("CORS_ALLOWED_ORIGINS")
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: listOf(
                    "http://localhost:3000",
                    "http://localhost:3001",
                    "http://localhost:5173",
                    "http://127.0.0.1:3000",
                    "http://127.0.0.1:3001",
                    "http://127.0.0.1:5173",
                ),
        val allowedMethods: List<String> = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"),
        val allowedHeaders: List<String> = listOf("*"),
        val allowCredentials: Boolean = true,
        val maxAgeSeconds: Long = 3600L,
    )

    data class ObservabilityConfig(
        val requestLoggingEnabled: Boolean = true,
        val exceptionHandlerEnabled: Boolean = true,
        val excludedPaths: List<String> =
            listOf(
                "/actuator",
                "/v3/api-docs",
                "/swagger-ui",
                "/.well-known",
            ),
    )

    companion object {
        internal fun env(
            key: String,
            default: String,
        ): String = System.getenv(key)?.takeIf { it.isNotBlank() } ?: default

        internal fun envOrNull(key: String): String? = System.getenv(key)?.takeIf { it.isNotBlank() }

        fun defaultSchemeFor(baseDomain: String): String {
            val normalized = baseDomain.trim().lowercase()
            return if (
                normalized.endsWith(".local") ||
                normalized.endsWith(".localhost") ||
                normalized == "localhost" ||
                normalized.startsWith("127.")
            ) {
                "http"
            } else {
                "https"
            }
        }
    }
}

@WwsAppConfigDsl
class WwsAppConfigBuilder {
    var apiKey: String? = WwsAppConfig.envOrNull("WWS_APPLICATION_KEY")
    var applicationId: String? = WwsAppConfig.envOrNull("WWS_APPLICATION_ID")
    var tenantId: String? = WwsAppConfig.envOrNull("WWS_TENANT_ID")
    var baseDomain: String = WwsAppConfig.env("WWS_BASE_DOMAIN", "wws.local")
    var scheme: String? = WwsAppConfig.envOrNull("WWS_SCHEME")
    var ingressUri: String? = WwsAppConfig.envOrNull("WWS_INGRESS_URI")

    private val serviceOverrides = linkedMapOf<String, WwsAppConfig.ServiceEndpointOverride>()
    private var httpConfig = WwsAppConfig.HttpConfig()
    private var userAuthConfig = WwsAppConfig.UserAuthConfig()
    private var sessionConfig = WwsAppConfig.SessionConfig()
    private var corsConfig = WwsAppConfig.CorsConfig()
    private var observabilityConfig = WwsAppConfig.ObservabilityConfig()

    fun service(
        name: String,
        block: ServiceOverrideBuilder.() -> Unit,
    ) {
        val key = name.trim().lowercase()
        val existing = serviceOverrides[key] ?: WwsAppConfig.ServiceEndpointOverride()
        serviceOverrides[key] = ServiceOverrideBuilder(existing).apply(block).build()
    }

    fun http(block: HttpBuilder.() -> Unit) {
        httpConfig = HttpBuilder(httpConfig).apply(block).build()
    }

    fun userAuth(block: UserAuthBuilder.() -> Unit) {
        userAuthConfig = UserAuthBuilder(userAuthConfig).apply(block).build()
    }

    fun session(block: SessionBuilder.() -> Unit) {
        sessionConfig = SessionBuilder(sessionConfig).apply(block).build()
    }

    fun cors(block: CorsBuilder.() -> Unit) {
        corsConfig = CorsBuilder(corsConfig).apply(block).build()
    }

    fun observability(block: ObservabilityBuilder.() -> Unit) {
        observabilityConfig = ObservabilityBuilder(observabilityConfig).apply(block).build()
    }

    fun build(): WwsAppConfig {
        val cleanDomain = baseDomain.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        val effectiveScheme = scheme?.takeIf { it.isNotBlank() }?.trim()?.lowercase() ?: WwsAppConfig.defaultSchemeFor(cleanDomain)
        return WwsAppConfig(
            apiKey = apiKey?.takeIf { it.isNotBlank() }?.trim(),
            applicationId = applicationId?.takeIf { it.isNotBlank() }?.trim(),
            tenantId = tenantId?.takeIf { it.isNotBlank() }?.trim(),
            baseDomain = cleanDomain,
            scheme = effectiveScheme,
            ingressUri = ingressUri?.takeIf { it.isNotBlank() }?.trim()?.trimEnd('/'),
            serviceOverrides = serviceOverrides.toMap(),
            http = httpConfig,
            userAuth = userAuthConfig,
            session = sessionConfig,
            cors = corsConfig,
            observability = observabilityConfig,
        )
    }

    @WwsAppConfigDsl
    class ServiceOverrideBuilder(base: WwsAppConfig.ServiceEndpointOverride) {
        var baseUri: String? = base.baseUri
        var externalHost: String? = base.externalHost
        var grpcHost: String? = base.grpcHost
        var grpcPort: Int? = base.grpcPort
        var grpcPlaintext: Boolean? = base.grpcPlaintext

        fun build() =
            WwsAppConfig.ServiceEndpointOverride(
                baseUri = baseUri?.takeIf { it.isNotBlank() }?.trim()?.trimEnd('/'),
                externalHost = externalHost?.takeIf { it.isNotBlank() }?.trim(),
                grpcHost = grpcHost?.takeIf { it.isNotBlank() }?.trim(),
                grpcPort = grpcPort,
                grpcPlaintext = grpcPlaintext,
            )
    }

    @WwsAppConfigDsl
    class HttpBuilder(base: WwsAppConfig.HttpConfig) {
        var connectTimeoutMillis: Long = base.connectTimeoutMillis
        var readTimeoutMillis: Long = base.readTimeoutMillis
        var maxRetries: Int = base.maxRetries
        var initialBackoffMillis: Long = base.initialBackoffMillis
        var maxBackoffMillis: Long = base.maxBackoffMillis
        var maxTotalConnections: Int = base.maxTotalConnections
        var maxConnectionsPerRoute: Int = base.maxConnectionsPerRoute

        fun build() =
            WwsAppConfig.HttpConfig(
                connectTimeoutMillis = connectTimeoutMillis,
                readTimeoutMillis = readTimeoutMillis,
                maxRetries = maxRetries.coerceAtLeast(0),
                initialBackoffMillis = initialBackoffMillis.coerceAtLeast(10L),
                maxBackoffMillis = maxBackoffMillis.coerceAtLeast(initialBackoffMillis),
                maxTotalConnections = maxTotalConnections.coerceAtLeast(1),
                maxConnectionsPerRoute = maxConnectionsPerRoute.coerceAtLeast(1),
            )
    }

    @WwsAppConfigDsl
    class UserAuthBuilder(base: WwsAppConfig.UserAuthConfig) {
        var enabled: Boolean = base.enabled
        var jwksUrl: String? = base.jwksUrl
        var expectedIssuer: String = base.expectedIssuer
        var enforceApplicationMatch: Boolean = base.enforceApplicationMatch
        var enforceTenantMatch: Boolean = base.enforceTenantMatch
        var clockSkewSeconds: Long = base.clockSkewSeconds
        var jwksCacheTtlMillis: Long = base.jwksCacheTtlMillis
        var jwksRefreshCooldownMillis: Long = base.jwksRefreshCooldownMillis

        fun build() =
            WwsAppConfig.UserAuthConfig(
                enabled = enabled,
                jwksUrl = jwksUrl?.takeIf { it.isNotBlank() }?.trim(),
                expectedIssuer = expectedIssuer.trim(),
                enforceApplicationMatch = enforceApplicationMatch,
                enforceTenantMatch = enforceTenantMatch,
                clockSkewSeconds = clockSkewSeconds.coerceAtLeast(0L),
                jwksCacheTtlMillis = jwksCacheTtlMillis,
                jwksRefreshCooldownMillis = jwksRefreshCooldownMillis,
            )
    }

    @WwsAppConfigDsl
    class SessionBuilder(base: WwsAppConfig.SessionConfig) {
        var bearerHeaderEnabled: Boolean = base.bearerHeaderEnabled
        private var cookieConfig = base.cookies

        fun cookies(block: CookieBuilder.() -> Unit) {
            cookieConfig = CookieBuilder(cookieConfig).apply(block).build()
        }

        fun build() =
            WwsAppConfig.SessionConfig(
                bearerHeaderEnabled = bearerHeaderEnabled,
                cookies = cookieConfig,
            )
    }

    @WwsAppConfigDsl
    class CookieBuilder(base: WwsAppConfig.SessionConfig.CookieConfig) {
        var enabled: Boolean = base.enabled
        var autoRefresh: Boolean = base.autoRefresh
        var accessCookieName: String = base.accessCookieName
        var refreshCookieName: String = base.refreshCookieName
        var domain: String? = base.domain
        var path: String = base.path
        var sameSite: String = base.sameSite
        var secure: Boolean? = base.secure
        var accessMaxAgeSeconds: Long? = base.accessMaxAgeSeconds
        var refreshMaxAgeSeconds: Long = base.refreshMaxAgeSeconds

        fun build() =
            WwsAppConfig.SessionConfig.CookieConfig(
                enabled = enabled,
                autoRefresh = autoRefresh,
                accessCookieName = accessCookieName.trim(),
                refreshCookieName = refreshCookieName.trim(),
                domain = domain?.takeIf { it.isNotBlank() }?.trim(),
                path = path.ifBlank { "/" },
                sameSite = sameSite.ifBlank { "Lax" },
                secure = secure,
                accessMaxAgeSeconds = accessMaxAgeSeconds,
                refreshMaxAgeSeconds = refreshMaxAgeSeconds,
            )
    }

    @WwsAppConfigDsl
    class CorsBuilder(base: WwsAppConfig.CorsConfig) {
        var enabled: Boolean = base.enabled
        var allowedOrigins: List<String> = base.allowedOrigins
        var allowedMethods: List<String> = base.allowedMethods
        var allowedHeaders: List<String> = base.allowedHeaders
        var allowCredentials: Boolean = base.allowCredentials
        var maxAgeSeconds: Long = base.maxAgeSeconds

        fun build() =
            WwsAppConfig.CorsConfig(
                enabled = enabled,
                allowedOrigins = allowedOrigins,
                allowedMethods = allowedMethods,
                allowedHeaders = allowedHeaders,
                allowCredentials = allowCredentials,
                maxAgeSeconds = maxAgeSeconds,
            )
    }

    @WwsAppConfigDsl
    class ObservabilityBuilder(base: WwsAppConfig.ObservabilityConfig) {
        var requestLoggingEnabled: Boolean = base.requestLoggingEnabled
        var exceptionHandlerEnabled: Boolean = base.exceptionHandlerEnabled
        var excludedPaths: List<String> = base.excludedPaths

        fun build() =
            WwsAppConfig.ObservabilityConfig(
                requestLoggingEnabled = requestLoggingEnabled,
                exceptionHandlerEnabled = exceptionHandlerEnabled,
                excludedPaths = excludedPaths,
            )
    }
}

fun wwsAppConfig(block: WwsAppConfigBuilder.() -> Unit): WwsAppConfig =
    WwsAppConfigBuilder().apply(block).build()
