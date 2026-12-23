package dev.wayron.wws.app.core.http

import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.WwsEndpointResolver
import dev.wayron.wws.app.core.context.WwsCallScope
import dev.wayron.wws.app.core.context.WwsRequestMetadataElement
import dev.wayron.wws.app.core.context.WwsUserContextElement
import dev.wayron.wws.app.core.exception.WwsConfigurationException
import dev.wayron.wws.app.core.exception.WwsNetworkException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.apache.hc.client5.http.config.ConnectionConfig
import org.apache.hc.client5.http.config.RequestConfig
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient
import org.apache.hc.client5.http.impl.classic.HttpClients
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder
import org.apache.hc.core5.http.ContentType
import org.apache.hc.core5.http.io.entity.EntityUtils
import org.apache.hc.core5.http.io.entity.StringEntity
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder
import org.apache.hc.core5.util.Timeout
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ThreadLocalRandom

enum class WwsHttpMethod(
    val isNaturallyIdempotent: Boolean,
) {
    GET(true),
    HEAD(true),
    OPTIONS(true),
    PUT(true),
    DELETE(true),
    POST(false),
    PATCH(false),
}

data class WwsHttpRequest(
    val serviceName: String,
    val method: WwsHttpMethod,
    val path: String,
    val queryParams: Map<String, String?> = emptyMap(),
    val bodyJson: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val scope: WwsCallScope = WwsCallScope.DEFAULT,
    val idempotentOverride: Boolean? = null,
    val requireApiKey: Boolean = true,
    val explicitUrl: String? = null,
) {
    val isRetryable: Boolean
        get() = idempotentOverride ?: (method.isNaturallyIdempotent || headers.keys.any { it.equals("Idempotency-Key", ignoreCase = true) })
}

data class WwsHttpResponse(
    val statusCode: Int,
    val body: String?,
    val headers: Map<String, List<String>>,
    val correlationId: String?,
) {
    val isSuccessful: Boolean
        get() = statusCode in 200..299

    fun firstHeader(name: String): String? =
        headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()

    fun retryAfterSeconds(): Long? = firstHeader("Retry-After")?.trim()?.toLongOrNull()
}

interface WwsHttpTransport : Closeable {
    fun execute(request: WwsHttpRequest): WwsHttpResponse

    suspend fun executeAsync(request: WwsHttpRequest): WwsHttpResponse =
        withContext(Dispatchers.IO + WwsUserContextElement() + WwsRequestMetadataElement()) {
            execute(request)
        }

    override fun close() {}
}

class ApacheWwsHttpTransport(
    private val config: WwsAppConfig,
    private val endpointResolver: WwsEndpointResolver = WwsEndpointResolver(config),
    private val httpClient: CloseableHttpClient = buildDefaultClient(config.http),
    private val sleeper: (Long) -> Unit = { millis -> Thread.sleep(millis) },
) : WwsHttpTransport {
    private val log = LoggerFactory.getLogger(ApacheWwsHttpTransport::class.java)

    override fun execute(request: WwsHttpRequest): WwsHttpResponse {
        val prepared = prepareExecution(request)
        val maxAttempts = if (request.isRetryable) config.http.maxRetries + 1 else 1
        var attempt = 0

        while (true) {
            attempt++
            try {
                val response = executeSingleAttempt(prepared)
                if (attempt < maxAttempts && shouldRetryStatus(response.statusCode)) {
                    val waitMillis = computeWaitMillis(attempt, response.retryAfterSeconds())
                    log.debug(
                        "Retrying WWS HTTP {} {} (status={}, attempt={}/{}, wait={}ms)",
                        request.method,
                        prepared.fullUrl,
                        response.statusCode,
                        attempt,
                        maxAttempts,
                        waitMillis,
                    )
                    sleeper(waitMillis)
                    continue
                }
                return response
            } catch (ex: IOException) {
                if (attempt < maxAttempts) {
                    val waitMillis = computeWaitMillis(attempt, null)
                    log.debug(
                        "Retrying WWS HTTP {} {} after network error '{}' (attempt={}/{}, wait={}ms)",
                        request.method,
                        prepared.fullUrl,
                        ex.message,
                        attempt,
                        maxAttempts,
                        waitMillis,
                    )
                    sleeper(waitMillis)
                    continue
                }
                throw WwsNetworkException(
                    serviceName = request.serviceName,
                    message = "Network error calling WWS service '${request.serviceName}' (${request.method} ${request.path}): ${ex.message}",
                    cause = ex,
                )
            }
        }
    }

    override suspend fun executeAsync(request: WwsHttpRequest): WwsHttpResponse {
        val prepared = prepareExecution(request)
        val maxAttempts = if (request.isRetryable) config.http.maxRetries + 1 else 1
        var attempt = 0

        while (true) {
            attempt++
            try {
                val response =
                    withContext(Dispatchers.IO) {
                        executeSingleAttempt(prepared)
                    }
                if (attempt < maxAttempts && shouldRetryStatus(response.statusCode)) {
                    val waitMillis = computeWaitMillis(attempt, response.retryAfterSeconds())
                    delay(waitMillis)
                    continue
                }
                return response
            } catch (ex: IOException) {
                if (attempt < maxAttempts) {
                    val waitMillis = computeWaitMillis(attempt, null)
                    delay(waitMillis)
                    continue
                }
                throw WwsNetworkException(
                    serviceName = request.serviceName,
                    message = "Network error calling WWS service '${request.serviceName}' (${request.method} ${request.path}): ${ex.message}",
                    cause = ex,
                )
            }
        }
    }

    private data class PreparedRequest(
        val method: WwsHttpMethod,
        val fullUrl: String,
        val headers: Map<String, String>,
        val bodyJson: String?,
        val correlationId: String,
    )

    private fun prepareExecution(request: WwsHttpRequest): PreparedRequest {
        val apiKey = config.apiKey?.takeIf { it.isNotBlank() }
        if (request.requireApiKey && apiKey == null) {
            throw WwsConfigurationException(
                "Missing WWS-Application-Key. Configure 'apiKey' in wwsAppConfig { ... } or set WWS_APPLICATION_KEY.",
            )
        }

        val correlationId = request.scope.resolveCorrelationId()
        val userAccessToken = request.scope.resolveUserAccessToken()
        val clientIp = request.scope.resolveClientIp()
        val clientUserAgent = request.scope.resolveClientUserAgent()

        val (targetUrl, hostOverride) =
            if (!request.explicitUrl.isNullOrBlank()) {
                appendQueryParams(request.explicitUrl, request.queryParams) to null
            } else {
                val resolved = endpointResolver.resolveHttp(request.serviceName)
                val pathWithQuery = appendQueryParams(request.path, request.queryParams)
                val overrideHost = if (resolved.usesIngressOverride) resolved.virtualHostHeader else null
                resolved.buildUri(pathWithQuery) to overrideHost
            }

        val mergedHeaders = linkedMapOf<String, String>()
        mergedHeaders[HEADER_ACCEPT] = "application/json"
        mergedHeaders[HEADER_CORRELATION_ID] = correlationId

        if (apiKey != null) {
            mergedHeaders[HEADER_APPLICATION_KEY] = apiKey
        }
        if (hostOverride != null) {
            mergedHeaders[HEADER_HOST] = hostOverride
        }
        if (userAccessToken != null) {
            val bearerValue = "Bearer $userAccessToken"
            mergedHeaders[HEADER_USER_TOKEN] = bearerValue
            mergedHeaders[HEADER_AUTHORIZATION] = bearerValue
        }
        if (clientIp != null) {
            mergedHeaders[HEADER_FORWARDED_FOR] = clientIp
        }
        if (clientUserAgent != null) {
            mergedHeaders[HEADER_USER_AGENT] = clientUserAgent
        } else {
            mergedHeaders[HEADER_USER_AGENT] = DEFAULT_SDK_USER_AGENT
        }

        request.scope.extraHeaders.forEach { (k, v) -> mergedHeaders[k] = v }
        request.headers.forEach { (k, v) -> mergedHeaders[k] = v }

        return PreparedRequest(
            method = request.method,
            fullUrl = targetUrl,
            headers = mergedHeaders,
            bodyJson = request.bodyJson,
            correlationId = correlationId,
        )
    }

    private fun executeSingleAttempt(prepared: PreparedRequest): WwsHttpResponse {
        val builder = ClassicRequestBuilder.create(prepared.method.name).setUri(prepared.fullUrl)
        prepared.headers.forEach { (name, value) ->
            builder.setHeader(name, value)
        }
        if (prepared.bodyJson != null) {
            builder.setEntity(StringEntity(prepared.bodyJson, ContentType.APPLICATION_JSON))
        }

        return httpClient.execute(builder.build()) { classicResponse ->
            val statusCode = classicResponse.code
            val bodyString = classicResponse.entity?.let { EntityUtils.toString(it, Charsets.UTF_8) }
            val headersMap = linkedMapOf<String, MutableList<String>>()
            for (header in classicResponse.headers) {
                headersMap.getOrPut(header.name) { mutableListOf() }.add(header.value)
            }
            val responseCorrelationId =
                headersMap.entries
                    .firstOrNull { it.key.equals(HEADER_CORRELATION_ID, ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()
                    ?: prepared.correlationId

            WwsHttpResponse(
                statusCode = statusCode,
                body = bodyString,
                headers = headersMap,
                correlationId = responseCorrelationId,
            )
        }
    }

    private fun shouldRetryStatus(statusCode: Int): Boolean = statusCode in RETRYABLE_STATUS_CODES

    private fun computeWaitMillis(
        attempt: Int,
        retryAfterSeconds: Long?,
    ): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0) {
            return (retryAfterSeconds * 1000L).coerceAtMost(config.http.maxBackoffMillis * 5)
        }
        val exponential = config.http.initialBackoffMillis * (1L shl (attempt - 1).coerceAtMost(10))
        val capped = exponential.coerceAtMost(config.http.maxBackoffMillis)
        val jitter = ThreadLocalRandom.current().nextLong(0L, (capped / 3L).coerceAtLeast(1L) + 1L)
        return (capped + jitter).coerceAtMost(config.http.maxBackoffMillis)
    }

    override fun close() {
        runCatching { httpClient.close() }
    }

    companion object {
        const val HEADER_APPLICATION_KEY = "WWS-Application-Key"
        const val HEADER_USER_TOKEN = "X-User-Token"
        const val HEADER_AUTHORIZATION = "Authorization"
        const val HEADER_CORRELATION_ID = "X-Request-Id"
        const val HEADER_HOST = "Host"
        const val HEADER_ACCEPT = "Accept"
        const val HEADER_USER_AGENT = "User-Agent"
        const val HEADER_FORWARDED_FOR = "X-Forwarded-For"
        const val DEFAULT_SDK_USER_AGENT = "wws-app-sdk-kotlin/0.1.0"

        private val RETRYABLE_STATUS_CODES = setOf(429, 502, 503, 504)

        internal fun appendQueryParams(
            pathOrUrl: String,
            queryParams: Map<String, String?>,
        ): String {
            val active = queryParams.filterValues { !it.isNullOrBlank() }
            if (active.isEmpty()) return pathOrUrl
            val encoded =
                active.entries.joinToString("&") { (k, v) ->
                    "${java.net.URLEncoder.encode(k, Charsets.UTF_8)}=${java.net.URLEncoder.encode(v!!, Charsets.UTF_8)}"
                }
            val separator = if (pathOrUrl.contains('?')) "&" else "?"
            return "$pathOrUrl$separator$encoded"
        }

        fun buildDefaultClient(httpConfig: WwsAppConfig.HttpConfig): CloseableHttpClient {
            val connectionConfig =
                ConnectionConfig
                    .custom()
                    .setConnectTimeout(Timeout.ofMilliseconds(httpConfig.connectTimeoutMillis))
                    .setSocketTimeout(Timeout.ofMilliseconds(httpConfig.readTimeoutMillis))
                    .build()

            val connectionManager =
                PoolingHttpClientConnectionManagerBuilder
                    .create()
                    .setDefaultConnectionConfig(connectionConfig)
                    .setMaxConnTotal(httpConfig.maxTotalConnections)
                    .setMaxConnPerRoute(httpConfig.maxConnectionsPerRoute)
                    .build()

            val requestConfig =
                RequestConfig
                    .custom()
                    .setConnectionRequestTimeout(Timeout.ofMilliseconds(httpConfig.connectTimeoutMillis))
                    .setResponseTimeout(Timeout.ofMilliseconds(httpConfig.readTimeoutMillis))
                    .build()

            return HttpClients
                .custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .build()
        }
    }
}
