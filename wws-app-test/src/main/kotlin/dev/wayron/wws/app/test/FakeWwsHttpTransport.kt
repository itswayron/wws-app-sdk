package dev.wayron.wws.app.test

import dev.wayron.wws.app.core.http.WwsHttpMethod
import dev.wayron.wws.app.core.http.WwsHttpRequest
import dev.wayron.wws.app.core.http.WwsHttpResponse
import dev.wayron.wws.app.core.http.WwsHttpTransport
import dev.wayron.wws.app.core.http.WwsJson
import tools.jackson.databind.ObjectMapper
import java.util.concurrent.CopyOnWriteArrayList

class FakeWwsHttpTransport(
    private val objectMapper: ObjectMapper = WwsJson.defaultMapper,
) : WwsHttpTransport {
    data class CapturedExchange(
        val request: WwsHttpRequest,
        val resolvedUserAccessToken: String?,
        val resolvedCorrelationId: String,
        val resolvedClientIp: String?,
        val resolvedClientUserAgent: String?,
    )

    private data class StubRoute(
        val predicate: (WwsHttpRequest) -> Boolean,
        val responder: (WwsHttpRequest) -> WwsHttpResponse,
    )

    private val routes = CopyOnWriteArrayList<StubRoute>()
    private val queuedResponses = ArrayDeque<WwsHttpResponse>()
    val recordedRequests = CopyOnWriteArrayList<WwsHttpRequest>()
    val capturedExchanges = CopyOnWriteArrayList<CapturedExchange>()

    fun enqueueJson(
        statusCode: Int = 200,
        body: Any? = null,
        headers: Map<String, List<String>> = mapOf("Content-Type" to listOf("application/json")),
        correlationId: String = "test-corr-id",
    ) {
        val raw =
            when (body) {
                null -> null
                is String -> body
                else -> objectMapper.writeValueAsString(body)
            }
        queuedResponses.addLast(
            WwsHttpResponse(
                statusCode = statusCode,
                body = raw,
                headers = headers,
                correlationId = correlationId,
            ),
        )
    }

    fun onRequest(
        serviceName: String? = null,
        method: WwsHttpMethod? = null,
        path: String? = null,
        responder: (WwsHttpRequest) -> WwsHttpResponse,
    ) {
        routes.add(
            StubRoute(
                predicate = { req ->
                    (serviceName == null || req.serviceName.equals(serviceName, ignoreCase = true)) &&
                        (method == null || req.method == method) &&
                        (path == null || req.path == path)
                },
                responder = responder,
            ),
        )
    }

    fun onJson(
        serviceName: String? = null,
        method: WwsHttpMethod? = null,
        path: String? = null,
        statusCode: Int = 200,
        responseBody: Any? = null,
        headers: Map<String, List<String>> = mapOf("Content-Type" to listOf("application/json")),
    ) {
        onRequest(serviceName, method, path) { req ->
            val raw =
                when (responseBody) {
                    null -> null
                    is String -> responseBody
                    else -> objectMapper.writeValueAsString(responseBody)
                }
            WwsHttpResponse(
                statusCode = statusCode,
                body = raw,
                headers = headers,
                correlationId = req.scope.resolveCorrelationId(),
            )
        }
    }

    override fun execute(request: WwsHttpRequest): WwsHttpResponse {
        recordedRequests.add(request)
        capturedExchanges.add(
            CapturedExchange(
                request = request,
                resolvedUserAccessToken = request.scope.resolveUserAccessToken(),
                resolvedCorrelationId = request.scope.resolveCorrelationId(),
                resolvedClientIp = request.scope.resolveClientIp(),
                resolvedClientUserAgent = request.scope.resolveClientUserAgent(),
            ),
        )
        if (queuedResponses.isNotEmpty()) {
            return queuedResponses.removeFirst()
        }
        val matched = routes.lastOrNull { it.predicate(request) }
        if (matched != null) {
            return matched.responder(request)
        }
        return WwsHttpResponse(
            statusCode = 404,
            body = """{"type":"NOT_FOUND","message":"No stub matched ${request.method} ${request.serviceName}${request.path}","status":404,"error":"Not Found"}""",
            headers = mapOf("Content-Type" to listOf("application/json")),
            correlationId = request.scope.resolveCorrelationId(),
        )
    }

    fun lastRequest(): WwsHttpRequest =
        recordedRequests.lastOrNull() ?: throw IllegalStateException("No WWS HTTP requests were recorded")

    fun clear() {
        recordedRequests.clear()
        capturedExchanges.clear()
        queuedResponses.clear()
        routes.clear()
    }
}
