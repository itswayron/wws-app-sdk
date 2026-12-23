package dev.wayron.wws.app.spring.web

import dev.wayron.wws.app.core.exception.WwsApiErrorPayload
import dev.wayron.wws.app.core.exception.WwsApiStatus
import dev.wayron.wws.app.core.exception.WwsLocalAuthException
import dev.wayron.wws.app.core.exception.WwsNetworkException
import dev.wayron.wws.app.core.exception.WwsRemoteApiException
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.time.Instant

@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE - 10)
class WwsAppExceptionHandler {
    private val log = LoggerFactory.getLogger(WwsAppExceptionHandler::class.java)

    @ExceptionHandler(WwsLocalAuthException::class)
    fun handleLocalAuthException(
        exception: WwsLocalAuthException,
        request: HttpServletRequest,
    ): ResponseEntity<WwsApiErrorPayload> {
        val requestId = resolveRequestId(request)
        val reqSummary = formatRequest(request)
        log.warn("Local WWS Auth Rejection [{}] {} [{}]: {}", requestId ?: "none", reqSummary, exception.errorCode, exception.apiMessage)

        val payload =
            WwsApiErrorPayload(
                type = exception.errorCode,
                message = exception.apiMessage,
                instance = requestId,
                request = reqSummary,
                status = exception.statusCode,
                error = WwsApiStatus.reasonPhraseFor(exception.statusCode),
                timestamp = Instant.now().toString(),
            )
        return ResponseEntity.status(exception.statusCode).body(payload)
    }

    @ExceptionHandler(WwsRemoteApiException::class)
    fun handleRemoteApiException(
        exception: WwsRemoteApiException,
        request: HttpServletRequest,
    ): ResponseEntity<WwsApiErrorPayload> {
        val requestId = resolveRequestId(request) ?: exception.correlationId
        val reqSummary = formatRequest(request)
        if (exception.statusCode >= 500) {
            log.error(
                "Upstream WWS Service Error [{}] {} -> service={} [{}]: {}",
                requestId ?: "none",
                reqSummary,
                exception.serviceName,
                exception.errorCode,
                exception.apiMessage,
            )
        } else {
            log.warn(
                "Upstream WWS Service Rejection [{}] {} -> service={} [{}]: {}",
                requestId ?: "none",
                reqSummary,
                exception.serviceName,
                exception.errorCode,
                exception.apiMessage,
            )
        }

        val payload =
            WwsApiErrorPayload(
                type = exception.errorCode,
                message = exception.apiMessage,
                instance = requestId,
                request = reqSummary,
                status = exception.statusCode,
                error = WwsApiStatus.reasonPhraseFor(exception.statusCode),
                timestamp = Instant.now().toString(),
                details = exception.details,
            ).withExtraProperties(exception.extraProperties)

        return ResponseEntity.status(exception.statusCode).body(payload)
    }

    @ExceptionHandler(WwsNetworkException::class)
    fun handleWwsNetworkException(
        exception: WwsNetworkException,
        request: HttpServletRequest,
    ): ResponseEntity<WwsApiErrorPayload> {
        val requestId = resolveRequestId(request)
        val reqSummary = formatRequest(request)
        log.error("WWS Upstream Unreachable [{}] {}: {}", requestId ?: "none", reqSummary, exception.message)

        val payload =
            WwsApiErrorPayload(
                type = "WWS_UPSTREAM_UNAVAILABLE",
                message = "Temporary error communicating with WWS service '${exception.serviceName}'",
                instance = requestId,
                request = reqSummary,
                status = WwsApiStatus.BAD_GATEWAY.code,
                error = WwsApiStatus.BAD_GATEWAY.reasonPhrase,
                timestamp = Instant.now().toString(),
            )
        return ResponseEntity.status(WwsApiStatus.BAD_GATEWAY.code).body(payload)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidationException(
        exception: MethodArgumentNotValidException,
        request: HttpServletRequest,
    ): ResponseEntity<WwsApiErrorPayload> {
        val requestId = resolveRequestId(request)
        val reqSummary = formatRequest(request)
        val details =
            exception.bindingResult.fieldErrors.map { fieldError ->
                "${fieldError.field}: ${fieldError.defaultMessage ?: "Invalid value"}"
            }

        val payload =
            WwsApiErrorPayload(
                type = "VALIDATION_FAILED",
                message = "Request validation failed",
                instance = requestId,
                request = reqSummary,
                status = WwsApiStatus.BAD_REQUEST.code,
                error = WwsApiStatus.BAD_REQUEST.reasonPhrase,
                timestamp = Instant.now().toString(),
                details = details,
            )
        return ResponseEntity.status(WwsApiStatus.BAD_REQUEST.code).body(payload)
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleMalformedJson(
        exception: HttpMessageNotReadableException,
        request: HttpServletRequest,
    ): ResponseEntity<WwsApiErrorPayload> {
        val requestId = resolveRequestId(request)
        val reqSummary = formatRequest(request)
        val payload =
            WwsApiErrorPayload(
                type = "MALFORMED_REQUEST",
                message = "Malformed JSON request body",
                instance = requestId,
                request = reqSummary,
                status = WwsApiStatus.BAD_REQUEST.code,
                error = WwsApiStatus.BAD_REQUEST.reasonPhrase,
                timestamp = Instant.now().toString(),
            )
        return ResponseEntity.status(WwsApiStatus.BAD_REQUEST.code).body(payload)
    }

    private fun formatRequest(request: HttpServletRequest): String = "${request.method} ${request.requestURI}"

    private fun resolveRequestId(request: HttpServletRequest): String? =
        MDC.get(WwsAppRequestContextFilter.MDC_REQUEST_ID)
            ?: (request.getAttribute(WwsAppRequestContextFilter.ATTR_REQUEST_ID) as? String)
            ?: request.getHeader(WwsAppRequestContextFilter.HEADER_REQUEST_ID)
}
