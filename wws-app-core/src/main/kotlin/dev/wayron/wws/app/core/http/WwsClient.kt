package dev.wayron.wws.app.core.http

import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.WwsEndpointResolver
import dev.wayron.wws.app.core.context.WwsCallScope
import dev.wayron.wws.app.core.context.WwsScopedClient
import dev.wayron.wws.app.core.exception.WwsApiErrorPayload
import dev.wayron.wws.app.core.exception.WwsErrorMapperRegistry
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.JavaType
import tools.jackson.databind.ObjectMapper
import java.io.Closeable

class WwsClient(
    val config: WwsAppConfig,
    val transport: WwsHttpTransport = ApacheWwsHttpTransport(config),
    val objectMapper: ObjectMapper = WwsJson.defaultMapper,
    val endpointResolver: WwsEndpointResolver = WwsEndpointResolver(config),
    override val currentScope: WwsCallScope = WwsCallScope.DEFAULT,
) : WwsScopedClient<WwsClient>,
    Closeable {
    override fun withScope(scope: WwsCallScope): WwsClient =
        WwsClient(
            config = config,
            transport = transport,
            objectMapper = objectMapper,
            endpointResolver = endpointResolver,
            currentScope = scope,
        )

    fun service(serviceName: String): WwsServiceClient =
        WwsServiceClient(
            serviceName = serviceName.trim().lowercase(),
            transport = transport,
            objectMapper = objectMapper,
            currentScope = currentScope,
        )

    override fun close() {
        transport.close()
    }
}

class WwsServiceClient(
    val serviceName: String,
    val transport: WwsHttpTransport,
    val objectMapper: ObjectMapper = WwsJson.defaultMapper,
    override val currentScope: WwsCallScope = WwsCallScope.DEFAULT,
) : WwsScopedClient<WwsServiceClient> {
    override fun withScope(scope: WwsCallScope): WwsServiceClient =
        WwsServiceClient(
            serviceName = serviceName,
            transport = transport,
            objectMapper = objectMapper,
            currentScope = scope,
        )

    fun <T> execute(
        method: WwsHttpMethod,
        path: String,
        responseType: JavaType,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ): T {
        val request = buildHttpRequest(method, path, body, queryParams, headers, idempotentOverride)
        val response = transport.execute(request)
        return decodeOrThrow(response, responseType)
    }

    suspend fun <T> executeAsync(
        method: WwsHttpMethod,
        path: String,
        responseType: JavaType,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ): T {
        val request = buildHttpRequest(method, path, body, queryParams, headers, idempotentOverride)
        val response = transport.executeAsync(request)
        return decodeOrThrow(response, responseType)
    }

    fun executeUnit(
        method: WwsHttpMethod,
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ) {
        val request = buildHttpRequest(method, path, body, queryParams, headers, idempotentOverride)
        val response = transport.execute(request)
        ensureSuccessOrThrow(response)
    }

    suspend fun executeUnitAsync(
        method: WwsHttpMethod,
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ) {
        val request = buildHttpRequest(method, path, body, queryParams, headers, idempotentOverride)
        val response = transport.executeAsync(request)
        ensureSuccessOrThrow(response)
    }

    inline fun <reified T> get(
        path: String,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): T = execute(WwsHttpMethod.GET, path, javaTypeOf<T>(), null, queryParams, headers)

    suspend inline fun <reified T> getAsync(
        path: String,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): T = executeAsync(WwsHttpMethod.GET, path, javaTypeOf<T>(), null, queryParams, headers)

    inline fun <reified T> post(
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ): T = execute(WwsHttpMethod.POST, path, javaTypeOf<T>(), body, queryParams, headers, idempotentOverride)

    suspend inline fun <reified T> postAsync(
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ): T = executeAsync(WwsHttpMethod.POST, path, javaTypeOf<T>(), body, queryParams, headers, idempotentOverride)

    inline fun <reified T> put(
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): T = execute(WwsHttpMethod.PUT, path, javaTypeOf<T>(), body, queryParams, headers)

    suspend inline fun <reified T> putAsync(
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): T = executeAsync(WwsHttpMethod.PUT, path, javaTypeOf<T>(), body, queryParams, headers)

    inline fun <reified T> patch(
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ): T = execute(WwsHttpMethod.PATCH, path, javaTypeOf<T>(), body, queryParams, headers, idempotentOverride)

    suspend inline fun <reified T> patchAsync(
        path: String,
        body: Any? = null,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        idempotentOverride: Boolean? = null,
    ): T = executeAsync(WwsHttpMethod.PATCH, path, javaTypeOf<T>(), body, queryParams, headers, idempotentOverride)

    fun delete(
        path: String,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ) = executeUnit(WwsHttpMethod.DELETE, path, null, queryParams, headers)

    suspend fun deleteAsync(
        path: String,
        queryParams: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ) = executeUnitAsync(WwsHttpMethod.DELETE, path, null, queryParams, headers)

    inline fun <reified T> javaTypeOf(): JavaType =
        objectMapper.typeFactory.constructType(object : TypeReference<T>() {})

    private fun buildHttpRequest(
        method: WwsHttpMethod,
        path: String,
        body: Any?,
        queryParams: Map<String, String?>,
        headers: Map<String, String>,
        idempotentOverride: Boolean?,
    ): WwsHttpRequest {
        val serializedBody =
            when (body) {
                null -> null
                is String -> body
                else -> objectMapper.writeValueAsString(body)
            }
        return WwsHttpRequest(
            serviceName = serviceName,
            method = method,
            path = path,
            queryParams = queryParams,
            bodyJson = serializedBody,
            headers = headers,
            scope = currentScope,
            idempotentOverride = idempotentOverride,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> decodeOrThrow(
        response: WwsHttpResponse,
        responseType: JavaType,
    ): T {
        ensureSuccessOrThrow(response)
        if (responseType.rawClass == Unit::class.java || responseType.rawClass == Void::class.java) {
            return Unit as T
        }
        val rawBody = response.body
        if (rawBody.isNullOrBlank()) {
            throw WwsErrorMapperRegistry.toException(
                serviceName = serviceName,
                statusCode = response.statusCode,
                payload = null,
                rawBody = "Expected JSON response body from '$serviceName', got empty body",
                correlationId = response.correlationId,
            )
        }
        if (responseType.rawClass == String::class.java) {
            return rawBody as T
        }
        return objectMapper.readValue(rawBody, responseType)
    }

    private fun ensureSuccessOrThrow(response: WwsHttpResponse) {
        if (response.isSuccessful) return
        val parsedError =
            response.body
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { objectMapper.readValue(raw, WwsApiErrorPayload::class.java) }.getOrNull() }
                ?.takeIf { it.type != "UNKNOWN_ERROR" || response.body.contains("\"type\"") || response.body.contains("\"message\"") }

        throw WwsErrorMapperRegistry.toException(
            serviceName = serviceName,
            statusCode = response.statusCode,
            payload = parsedError,
            rawBody = response.body,
            correlationId = response.correlationId,
            retryAfterSeconds = response.retryAfterSeconds(),
        )
    }
}
