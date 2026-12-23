package dev.wayron.wws.app.core.exception

import com.fasterxml.jackson.annotation.JsonAnyGetter
import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonIgnore
import java.util.concurrent.CopyOnWriteArrayList

enum class WwsApiStatus(
    val code: Int,
    val reasonPhrase: String,
) {
    BAD_REQUEST(400, "Bad Request"),
    UNAUTHORIZED(401, "Unauthorized"),
    PAYMENT_REQUIRED(402, "Payment Required"),
    FORBIDDEN(403, "Forbidden"),
    NOT_FOUND(404, "Not Found"),
    METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
    CONFLICT(409, "Conflict"),
    GONE(410, "Gone"),
    PAYLOAD_TOO_LARGE(413, "Payload Too Large"),
    UNSUPPORTED_MEDIA_TYPE(415, "Unsupported Media Type"),
    UNPROCESSABLE_ENTITY(422, "Unprocessable Entity"),
    LOCKED(423, "Locked"),
    TOO_MANY_REQUESTS(429, "Too Many Requests"),
    INTERNAL_SERVER_ERROR(500, "Internal Server Error"),
    BAD_GATEWAY(502, "Bad Gateway"),
    SERVICE_UNAVAILABLE(503, "Service Unavailable"),
    GATEWAY_TIMEOUT(504, "Gateway Timeout"),
    ;

    companion object {
        fun fromCode(code: Int): WwsApiStatus? = entries.firstOrNull { it.code == code }

        fun reasonPhraseFor(code: Int): String = fromCode(code)?.reasonPhrase ?: "HTTP $code"
    }
}

data class WwsApiErrorPayload(
    val type: String = "UNKNOWN_ERROR",
    val message: String = "An unexpected error occurred",
    val instance: String? = null,
    val request: String? = null,
    val status: Int = 500,
    val error: String = "Internal Server Error",
    val timestamp: String? = null,
    val details: List<String?> = emptyList(),
) {
    @JsonIgnore
    private val dynamicProperties: MutableMap<String, Any?> = linkedMapOf()

    @JsonAnySetter
    fun putExtraProperty(
        key: String,
        value: Any?,
    ) {
        dynamicProperties[key] = value
    }

    @JsonAnyGetter
    fun extraProperties(): Map<String, Any?> = dynamicProperties.toMap()

    fun withExtraProperties(props: Map<String, Any?>): WwsApiErrorPayload =
        apply {
            dynamicProperties.putAll(props)
        }
}

open class WwsException(
    override val message: String,
    override val cause: Throwable? = null,
) : RuntimeException(message, cause)

class WwsConfigurationException(
    message: String,
) : WwsException(message)

class WwsNetworkException(
    val serviceName: String,
    message: String,
    cause: Throwable? = null,
) : WwsException(message, cause)

open class WwsRemoteApiException(
    val serviceName: String,
    val statusCode: Int,
    val errorCode: String,
    val apiMessage: String,
    val details: List<String> = emptyList(),
    val extraProperties: Map<String, Any?> = emptyMap(),
    val correlationId: String? = null,
    val errorPayload: WwsApiErrorPayload? = null,
) : WwsException("[$serviceName] HTTP $statusCode ($errorCode): $apiMessage")

class WwsRateLimitException(
    serviceName: String,
    val retryAfterSeconds: Long? = null,
    apiMessage: String = "Application rate limit exceeded",
    errorCode: String = "TOO_MANY_REQUESTS",
    details: List<String> = emptyList(),
    extraProperties: Map<String, Any?> = emptyMap(),
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsRemoteApiException(
        serviceName = serviceName,
        statusCode = 429,
        errorCode = errorCode,
        apiMessage = apiMessage,
        details = details,
        extraProperties = extraProperties,
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

class WwsInvalidApplicationKeyException(
    serviceName: String,
    statusCode: Int = 401,
    errorCode: String = "INVALID_API_KEY",
    apiMessage: String = "Missing, invalid, or disabled WWS-Application-Key",
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsRemoteApiException(
        serviceName = serviceName,
        statusCode = statusCode,
        errorCode = errorCode,
        apiMessage = apiMessage,
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

class WwsPermissionDeniedException(
    serviceName: String,
    errorCode: String = "FORBIDDEN_GATEWAY_PERMISSION",
    apiMessage: String = "Application does not hold the required WWS capability permission",
    details: List<String> = emptyList(),
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsRemoteApiException(
        serviceName = serviceName,
        statusCode = 403,
        errorCode = errorCode,
        apiMessage = apiMessage,
        details = details,
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

fun interface WwsDomainErrorMapper {
    fun mapOrNull(
        serviceName: String,
        statusCode: Int,
        payload: WwsApiErrorPayload,
        correlationId: String?,
        retryAfterSeconds: Long?,
    ): WwsRemoteApiException?
}

object WwsErrorMapperRegistry {
    private val mappers = CopyOnWriteArrayList<WwsDomainErrorMapper>()

    fun register(mapper: WwsDomainErrorMapper) {
        if (mapper !in mappers) {
            mappers.add(mapper)
        }
    }

    fun toException(
        serviceName: String,
        statusCode: Int,
        payload: WwsApiErrorPayload?,
        rawBody: String?,
        correlationId: String?,
        retryAfterSeconds: Long? = null,
    ): WwsRemoteApiException {
        val resolvedPayload =
            payload ?: WwsApiErrorPayload(
                type = "HTTP_$statusCode",
                message = rawBody?.takeIf { it.isNotBlank() } ?: WwsApiStatus.reasonPhraseFor(statusCode),
                status = statusCode,
                error = WwsApiStatus.reasonPhraseFor(statusCode),
            )

        for (mapper in mappers) {
            val mapped = mapper.mapOrNull(serviceName, statusCode, resolvedPayload, correlationId, retryAfterSeconds)
            if (mapped != null) {
                return mapped
            }
        }

        val code = resolvedPayload.type
        val cleanDetails = resolvedPayload.details.filterNotNull()
        val extras = resolvedPayload.extraProperties()

        if (statusCode == 429 || code == "RATE_LIMIT_EXCEEDED" || code == "TOO_MANY_REQUESTS") {
            return WwsRateLimitException(
                serviceName = serviceName,
                retryAfterSeconds = retryAfterSeconds,
                apiMessage = resolvedPayload.message,
                errorCode = code,
                details = cleanDetails,
                extraProperties = extras,
                correlationId = correlationId,
                errorPayload = resolvedPayload,
            )
        }

        if (code in setOf("MISSING_API_KEY", "INVALID_API_KEY", "UNAUTHORIZED_GATEWAY")) {
            return WwsInvalidApplicationKeyException(
                serviceName = serviceName,
                statusCode = statusCode,
                errorCode = code,
                apiMessage = resolvedPayload.message,
                correlationId = correlationId,
                errorPayload = resolvedPayload,
            )
        }

        if (code == "FORBIDDEN_GATEWAY_PERMISSION") {
            return WwsPermissionDeniedException(
                serviceName = serviceName,
                errorCode = code,
                apiMessage = resolvedPayload.message,
                details = cleanDetails,
                correlationId = correlationId,
                errorPayload = resolvedPayload,
            )
        }

        return WwsRemoteApiException(
            serviceName = serviceName,
            statusCode = statusCode,
            errorCode = code,
            apiMessage = resolvedPayload.message,
            details = cleanDetails,
            extraProperties = extras,
            correlationId = correlationId,
            errorPayload = resolvedPayload,
        )
    }
}

sealed class WwsLocalAuthException(
    val statusCode: Int,
    val errorCode: String,
    val apiMessage: String,
) : WwsException(apiMessage) {
    fun toErrorPayload(
        requestSummary: String? = null,
        instance: String? = null,
    ): WwsApiErrorPayload =
        WwsApiErrorPayload(
            type = errorCode,
            message = apiMessage,
            instance = instance,
            request = requestSummary,
            status = statusCode,
            error = WwsApiStatus.reasonPhraseFor(statusCode),
        )
}

open class WwsUnauthorizedUserException(
    apiMessage: String = "End-user authentication is required",
    errorCode: String = "UNAUTHORIZED_USER",
) : WwsLocalAuthException(
        statusCode = 401,
        errorCode = errorCode,
        apiMessage = apiMessage,
    )

class WwsTokenExpiredException(
    apiMessage: String = "End-user access token is expired",
) : WwsUnauthorizedUserException(
        apiMessage = apiMessage,
        errorCode = "TOKEN_EXPIRED",
    )

class WwsApplicationMismatchException(
    apiMessage: String = "End-user token belongs to a different tenant or application",
) : WwsLocalAuthException(
        statusCode = 403,
        errorCode = "CROSS_APPLICATION_TOKEN",
        apiMessage = apiMessage,
    )

class WwsForbiddenUserException(
    apiMessage: String = "Authenticated user lacks required permissions for this resource",
) : WwsLocalAuthException(
        statusCode = 403,
        errorCode = "FORBIDDEN_USER",
        apiMessage = apiMessage,
    )

class WwsEmailVerificationRequiredException(
    apiMessage: String = "Email verification is required to access this resource",
) : WwsLocalAuthException(
        statusCode = 403,
        errorCode = "EMAIL_VERIFICATION_REQUIRED",
        apiMessage = apiMessage,
    )

class WwsMfaEnrollmentRequiredException(
    apiMessage: String = "Two-factor authentication (MFA) must be enabled to access this resource",
) : WwsLocalAuthException(
        statusCode = 403,
        errorCode = "MFA_REQUIRED_BY_POLICY",
        apiMessage = apiMessage,
    )
