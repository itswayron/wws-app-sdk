package dev.wayron.wws.app.auth.exception

import dev.wayron.wws.app.core.exception.WwsApiErrorPayload
import dev.wayron.wws.app.core.exception.WwsDomainErrorMapper
import dev.wayron.wws.app.core.exception.WwsErrorMapperRegistry
import dev.wayron.wws.app.core.exception.WwsRemoteApiException

open class WwsAuthException(
    statusCode: Int,
    errorCode: String,
    apiMessage: String,
    details: List<String> = emptyList(),
    extraProperties: Map<String, Any?> = emptyMap(),
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsRemoteApiException(
        serviceName = "auth",
        statusCode = statusCode,
        errorCode = errorCode,
        apiMessage = apiMessage,
        details = details,
        extraProperties = extraProperties,
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

class WwsInvalidCredentialsException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(401, "INVALID_CREDENTIALS", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsAccountLockedException(
    val minutesRemaining: Long?,
    apiMessage: String,
    extraProperties: Map<String, Any?> = emptyMap(),
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(
        statusCode = 423,
        errorCode = "ACCOUNT_LOCKED",
        apiMessage = apiMessage,
        extraProperties = extraProperties,
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

class WwsAccountSuspendedException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(403, "ACCOUNT_SUSPENDED", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsAccountPendingVerificationException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(403, "ACCOUNT_PENDING_VERIFICATION", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsUserAlreadyExistsException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(409, "USER_ALREADY_EXISTS", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsInvalidAuthTokenException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(401, "INVALID_TOKEN", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsPasswordPolicyException(
    apiMessage: String,
    details: List<String> = emptyList(),
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(
        statusCode = 400,
        errorCode = "PASSWORD_POLICY_VIOLATION",
        apiMessage = apiMessage,
        details = details,
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

class WwsRegistrationDisabledException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(403, "REGISTRATION_DISABLED", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsPasswordChangeDisabledException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(403, "PASSWORD_CHANGE_DISABLED", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsUserNotFoundException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(404, "USER_NOT_FOUND", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsSessionNotFoundException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(404, "SESSION_NOT_FOUND", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsInvalidMfaCodeException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(401, "INVALID_MFA_CODE", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

class WwsMfaPolicyViolationException(
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(403, "MFA_POLICY_VIOLATION", apiMessage, correlationId = correlationId, errorPayload = errorPayload)

internal class WwsMfaChallengeInternalException(
    val mfaToken: String,
    val expiresInSeconds: Long,
    apiMessage: String,
    correlationId: String? = null,
    errorPayload: WwsApiErrorPayload? = null,
) : WwsAuthException(
        statusCode = 401,
        errorCode = "MFA_REQUIRED",
        apiMessage = apiMessage,
        extraProperties = mapOf("mfaToken" to mfaToken, "expiresIn" to expiresInSeconds),
        correlationId = correlationId,
        errorPayload = errorPayload,
    )

object WwsAuthErrorMapper : WwsDomainErrorMapper {
    fun ensureRegistered() {
        WwsErrorMapperRegistry.register(this)
    }

    override fun mapOrNull(
        serviceName: String,
        statusCode: Int,
        payload: WwsApiErrorPayload,
        correlationId: String?,
        retryAfterSeconds: Long?,
    ): WwsRemoteApiException? {
        if (!serviceName.equals("auth", ignoreCase = true)) {
            return null
        }

        val extras = payload.extraProperties()
        val details = payload.details.filterNotNull()

        return when (payload.type) {
            "MFA_REQUIRED" -> {
                val mfaToken = extras["mfaToken"]?.toString()?.takeIf { it.isNotBlank() }
                val expiresIn = (extras["expiresIn"] as? Number)?.toLong() ?: extras["expiresIn"]?.toString()?.toLongOrNull() ?: 300L
                if (mfaToken != null) {
                    WwsMfaChallengeInternalException(
                        mfaToken = mfaToken,
                        expiresInSeconds = expiresIn,
                        apiMessage = payload.message,
                        correlationId = correlationId,
                        errorPayload = payload,
                    )
                } else {
                    WwsAuthException(statusCode, payload.type, payload.message, details, extras, correlationId, payload)
                }
            }
            "INVALID_CREDENTIALS" -> WwsInvalidCredentialsException(payload.message, correlationId, payload)
            "ACCOUNT_LOCKED" -> {
                val minutes =
                    (extras["minutesRemaining"] as? Number)?.toLong()
                        ?: extras["minutesRemaining"]?.toString()?.toLongOrNull()
                WwsAccountLockedException(minutes, payload.message, extras, correlationId, payload)
            }
            "ACCOUNT_SUSPENDED" -> WwsAccountSuspendedException(payload.message, correlationId, payload)
            "ACCOUNT_PENDING_VERIFICATION" -> WwsAccountPendingVerificationException(payload.message, correlationId, payload)
            "USER_ALREADY_EXISTS" -> WwsUserAlreadyExistsException(payload.message, correlationId, payload)
            "INVALID_TOKEN" -> WwsInvalidAuthTokenException(payload.message, correlationId, payload)
            "PASSWORD_POLICY_VIOLATION" -> WwsPasswordPolicyException(payload.message, details, correlationId, payload)
            "REGISTRATION_DISABLED" -> WwsRegistrationDisabledException(payload.message, correlationId, payload)
            "PASSWORD_CHANGE_DISABLED" -> WwsPasswordChangeDisabledException(payload.message, correlationId, payload)
            "USER_NOT_FOUND" -> WwsUserNotFoundException(payload.message, correlationId, payload)
            "SESSION_NOT_FOUND" -> WwsSessionNotFoundException(payload.message, correlationId, payload)
            "INVALID_MFA_CODE" -> WwsInvalidMfaCodeException(payload.message, correlationId, payload)
            "MFA_POLICY_VIOLATION" -> WwsMfaPolicyViolationException(payload.message, correlationId, payload)
            else -> null
        }
    }
}
