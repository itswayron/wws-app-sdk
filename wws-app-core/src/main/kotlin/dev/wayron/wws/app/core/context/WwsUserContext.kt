package dev.wayron.wws.app.core.context

import dev.wayron.wws.app.core.annotation.RequireWwsUser
import dev.wayron.wws.app.core.exception.WwsEmailVerificationRequiredException
import dev.wayron.wws.app.core.exception.WwsForbiddenUserException
import dev.wayron.wws.app.core.exception.WwsMfaEnrollmentRequiredException
import dev.wayron.wws.app.core.exception.WwsUnauthorizedUserException
import io.grpc.Context
import kotlinx.coroutines.ThreadContextElement
import java.security.Principal
import java.security.SecureRandom
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

data class WwsUserPrincipal(
    val userId: UUID,
    val email: String,
    val tenantId: String,
    val applicationId: String,
    val displayName: String? = null,
    val roles: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val emailVerified: Boolean = false,
    val mfaEnabled: Boolean = false,
    val sessionId: UUID? = null,
    val rawAccessToken: String? = null,
) : Principal {
    override fun getName(): String = userId.toString()

    fun hasRole(role: String): Boolean {
        val normalized = role.removePrefix("ROLE_").trim()
        return roles.any { it.removePrefix("ROLE_").equals(normalized, ignoreCase = true) }
    }

    fun hasAnyRole(requiredRoles: Collection<String>): Boolean =
        requiredRoles.isEmpty() || requiredRoles.any { hasRole(it) }

    fun hasPermission(permission: String): Boolean =
        permissions.contains("*") || permissions.contains(permission)

    fun hasAllPermissions(requiredPermissions: Collection<String>): Boolean =
        requiredPermissions.isEmpty() || requiredPermissions.all { hasPermission(it) }
}

object WwsUserContext {
    val GRPC_CONTEXT_KEY: Context.Key<WwsUserPrincipal> = Context.key("wws-app-user-principal")
    private val threadLocal = ThreadLocal<WwsUserPrincipal?>()

    fun set(principal: WwsUserPrincipal) {
        threadLocal.set(principal)
    }

    fun get(): WwsUserPrincipal? = threadLocal.get() ?: GRPC_CONTEXT_KEY.get()

    fun getRequired(): WwsUserPrincipal = get() ?: throw WwsUnauthorizedUserException()

    fun clear() {
        threadLocal.remove()
    }

    fun getThreadLocal(): WwsUserPrincipal? = threadLocal.get()

    fun enforceRequirement(requirement: RequireWwsUser): WwsUserPrincipal {
        val principal = getRequired()
        if (requirement.roles.isNotEmpty() && !principal.hasAnyRole(requirement.roles.toList())) {
            throw WwsForbiddenUserException(
                "Authenticated user lacks required role (expected one of: ${requirement.roles.joinToString(", ")})",
            )
        }
        if (requirement.permissions.isNotEmpty() && !principal.hasAllPermissions(requirement.permissions.toList())) {
            throw WwsForbiddenUserException(
                "Authenticated user lacks required permission (expected: ${requirement.permissions.joinToString(", ")})",
            )
        }
        if (requirement.requireEmailVerified && !principal.emailVerified) {
            throw WwsEmailVerificationRequiredException()
        }
        if (requirement.requireMfa && !principal.mfaEnabled) {
            throw WwsMfaEnrollmentRequiredException()
        }
        return principal
    }

    inline fun <T> withPrincipal(
        principal: WwsUserPrincipal?,
        block: () -> T,
    ): T {
        val previous = getThreadLocal()
        if (principal != null) {
            set(principal)
        } else {
            clear()
        }
        return try {
            block()
        } finally {
            if (previous != null) {
                set(previous)
            } else {
                clear()
            }
        }
    }
}

class WwsUserContextElement(
    private val principal: WwsUserPrincipal? = WwsUserContext.get(),
) : ThreadContextElement<WwsUserPrincipal?>,
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WwsUserContextElement>

    override fun updateThreadContext(context: CoroutineContext): WwsUserPrincipal? {
        val previous = WwsUserContext.getThreadLocal()
        if (principal != null) {
            WwsUserContext.set(principal)
        } else {
            WwsUserContext.clear()
        }
        return previous
    }

    override fun restoreThreadContext(
        context: CoroutineContext,
        oldState: WwsUserPrincipal?,
    ) {
        if (oldState != null) {
            WwsUserContext.set(oldState)
        } else {
            WwsUserContext.clear()
        }
    }
}

data class WwsRequestMetadata(
    val correlationId: String? = null,
    val clientIp: String? = null,
    val clientUserAgent: String? = null,
)

object WwsRequestMetadataContext {
    private val threadLocal = ThreadLocal<WwsRequestMetadata?>()
    private const val ID_LENGTH = 15
    private const val BASE62_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val secureRandom = SecureRandom()

    fun set(metadata: WwsRequestMetadata) {
        threadLocal.set(metadata)
    }

    fun get(): WwsRequestMetadata? = threadLocal.get()

    fun clear() {
        threadLocal.remove()
    }

    fun generateCorrelationId(): String =
        buildString(ID_LENGTH) {
            repeat(ID_LENGTH) {
                append(BASE62_CHARS[secureRandom.nextInt(BASE62_CHARS.length)])
            }
        }

    inline fun <T> withMetadata(
        metadata: WwsRequestMetadata?,
        block: () -> T,
    ): T {
        val previous = get()
        if (metadata != null) {
            set(metadata)
        } else {
            clear()
        }
        return try {
            block()
        } finally {
            if (previous != null) {
                set(previous)
            } else {
                clear()
            }
        }
    }
}

class WwsRequestMetadataElement(
    private val metadata: WwsRequestMetadata? = WwsRequestMetadataContext.get(),
) : ThreadContextElement<WwsRequestMetadata?>,
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WwsRequestMetadataElement>

    override fun updateThreadContext(context: CoroutineContext): WwsRequestMetadata? {
        val previous = WwsRequestMetadataContext.get()
        if (metadata != null) {
            WwsRequestMetadataContext.set(metadata)
        } else {
            WwsRequestMetadataContext.clear()
        }
        return previous
    }

    override fun restoreThreadContext(
        context: CoroutineContext,
        oldState: WwsRequestMetadata?,
    ) {
        if (oldState != null) {
            WwsRequestMetadataContext.set(oldState)
        } else {
            WwsRequestMetadataContext.clear()
        }
    }
}

sealed interface WwsAuthMode {
    data object Contextual : WwsAuthMode

    data object ApplicationOnly : WwsAuthMode

    data class ExplicitUser(
        val accessToken: String,
    ) : WwsAuthMode
}

data class WwsCallScope(
    val authMode: WwsAuthMode = WwsAuthMode.Contextual,
    val correlationId: String? = null,
    val clientIp: String? = null,
    val clientUserAgent: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    fun resolveUserAccessToken(): String? =
        when (authMode) {
            is WwsAuthMode.ApplicationOnly -> null
            is WwsAuthMode.ExplicitUser -> stripBearer(authMode.accessToken).takeIf { it.isNotBlank() }
            is WwsAuthMode.Contextual -> WwsUserContext.get()?.rawAccessToken?.let(::stripBearer)?.takeIf { it.isNotBlank() }
        }

    fun resolveCorrelationId(): String =
        correlationId?.takeIf { it.isNotBlank() }
            ?: WwsRequestMetadataContext.get()?.correlationId?.takeIf { it.isNotBlank() }
            ?: WwsRequestMetadataContext.generateCorrelationId()

    fun resolveClientIp(): String? =
        clientIp?.takeIf { it.isNotBlank() }
            ?: WwsRequestMetadataContext.get()?.clientIp?.takeIf { it.isNotBlank() }

    fun resolveClientUserAgent(): String? =
        clientUserAgent?.takeIf { it.isNotBlank() }
            ?: WwsRequestMetadataContext.get()?.clientUserAgent?.takeIf { it.isNotBlank() }

    companion object {
        val DEFAULT = WwsCallScope()

        internal fun stripBearer(raw: String): String =
            if (raw.startsWith("Bearer ", ignoreCase = true)) {
                raw.substring(7).trim()
            } else {
                raw.trim()
            }
    }
}

interface WwsScopedClient<Self> {
    fun withScope(scope: WwsCallScope): Self

    val currentScope: WwsCallScope

    fun asApplication(): Self = withScope(currentScope.copy(authMode = WwsAuthMode.ApplicationOnly))

    fun asUser(accessToken: String): Self =
        withScope(currentScope.copy(authMode = WwsAuthMode.ExplicitUser(accessToken)))

    fun asUser(principal: WwsUserPrincipal): Self {
        val token =
            principal.rawAccessToken?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("WwsUserPrincipal does not contain a rawAccessToken for outbound propagation")
        return asUser(token)
    }

    fun withCorrelationId(correlationId: String): Self =
        withScope(currentScope.copy(correlationId = correlationId))

    fun withClientInfo(
        clientIp: String? = null,
        userAgent: String? = null,
    ): Self =
        withScope(
            currentScope.copy(
                clientIp = clientIp ?: currentScope.clientIp,
                clientUserAgent = userAgent ?: currentScope.clientUserAgent,
            ),
        )

    fun withHeader(
        name: String,
        value: String,
    ): Self =
        withScope(currentScope.copy(extraHeaders = currentScope.extraHeaders + (name to value)))
}
