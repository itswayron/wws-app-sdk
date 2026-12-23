package dev.wayron.wws.app.auth.model

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue
import java.time.Instant
import java.util.UUID

enum class WwsUserStatus {
    ACTIVE,
    PENDING_VERIFICATION,
    SUSPENDED,
    DELETED,

    @JsonEnumDefaultValue
    UNKNOWN,
}

enum class WwsMfaPolicy {
    OPTIONAL,
    REQUIRED,
    DISABLED,

    @JsonEnumDefaultValue
    UNKNOWN,
}

enum class WwsEmailProviderType {
    WWS_MAIL,
    CUSTOM_SMTP,
    DEV_LOG,

    @JsonEnumDefaultValue
    UNKNOWN,
}

data class WwsUserProfile(
    val id: UUID,
    val tenantId: String,
    val applicationId: String,
    val email: String,
    val name: String? = null,
    val status: WwsUserStatus = WwsUserStatus.ACTIVE,
    val emailVerified: Boolean = false,
    val roles: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val metadata: Map<String, Any>? = null,
    val mfaEnabled: Boolean = false,
    val lastLoginAt: Instant? = null,
    val createdAt: Instant? = null,
)

data class WwsAuthSession(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val expiresIn: Long,
    val refreshToken: String,
    val user: WwsUserProfile,
)

sealed interface LoginResult {
    data class Authenticated(
        val session: WwsAuthSession,
    ) : LoginResult

    data class MfaRequired(
        val mfaToken: String,
        val expiresInSeconds: Long,
    ) : LoginResult
}

data class RegisterUserCommand(
    val email: String,
    val password: String,
    val name: String? = null,
    val roles: List<String>? = null,
    val permissions: List<String>? = null,
    val metadata: Map<String, Any>? = null,
)

data class AcceptInviteCommand(
    val token: String,
    val password: String,
    val name: String? = null,
)

data class UpdateUserProfileCommand(
    val name: String? = null,
    val metadata: Map<String, Any>? = null,
)

data class WwsActionMessage(
    val message: String,
    val devToken: String? = null,
)

data class WwsMfaSetupInfo(
    val secret: String,
    val otpauthUrl: String,
)

data class WwsMfaConfirmResult(
    val message: String = "2FA enabled successfully",
    val backupCodes: List<String> = emptyList(),
)

data class WwsActiveSession(
    val id: UUID,
    val ipAddress: String? = null,
    val userAgent: String? = null,
    val createdAt: Instant,
    val expiresAt: Instant,
    val current: Boolean = false,
)

data class WwsTokenConfig(
    val accessTokenTtlSeconds: Long = 3600,
    val refreshTokenTtlDays: Long = 30,
    val enableRotation: Boolean = true,
)

data class WwsPasswordPolicyConfig(
    val minLength: Int = 8,
    val requireComplexPassword: Boolean = true,
    val allowSelfPasswordChange: Boolean = true,
)

data class WwsVerificationConfig(
    val requireEmailVerification: Boolean = true,
    val allowSelfRegistration: Boolean = true,
)

data class WwsMfaConfig(
    val policy: WwsMfaPolicy = WwsMfaPolicy.OPTIONAL,
)

data class WwsSecurityConfig(
    val maxFailedAttempts: Int = 5,
    val lockoutDurationMinutes: Long = 15,
    val maxActiveSessions: Int = 5,
)

data class WwsEmailConfig(
    val provider: WwsEmailProviderType = WwsEmailProviderType.DEV_LOG,
    val fromEmail: String = "noreply@wws.local",
    val fromName: String = "WWS Auth",
    val smtpHost: String? = null,
    val smtpPort: Int? = null,
    val smtpUsername: String? = null,
    val smtpPassword: String? = null,
    val smtpUseSsl: Boolean? = null,
    val smtpEncryption: String? = null,
)

data class WwsApplicationAuthConfig(
    val tenantId: String,
    val applicationId: String,
    val tokens: WwsTokenConfig,
    val passwordPolicy: WwsPasswordPolicyConfig,
    val verification: WwsVerificationConfig,
    val mfa: WwsMfaConfig,
    val security: WwsSecurityConfig,
    val email: WwsEmailConfig,
    val allowedCallbackUrls: List<String> = emptyList(),
)

data class UpdateApplicationAuthConfigCommand(
    val tokens: WwsTokenConfig? = null,
    val passwordPolicy: WwsPasswordPolicyConfig? = null,
    val verification: WwsVerificationConfig? = null,
    val mfa: WwsMfaConfig? = null,
    val security: WwsSecurityConfig? = null,
    val email: WwsEmailConfig? = null,
    val allowedCallbackUrls: List<String>? = null,
)

data class WwsAdminUser(
    val id: UUID,
    val tenantId: String,
    val applicationId: String,
    val email: String,
    val name: String? = null,
    val status: WwsUserStatus = WwsUserStatus.ACTIVE,
    val emailVerified: Boolean = false,
    val roles: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val metadata: Map<String, Any>? = null,
    val mfaEnabled: Boolean = false,
    val failedLoginAttempts: Int = 0,
    val lockedUntil: Instant? = null,
    val lastLoginAt: Instant? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
)

data class AdminUpdateUserCommand(
    val name: String? = null,
    val status: WwsUserStatus? = null,
    val emailVerified: Boolean? = null,
    val roles: List<String>? = null,
    val permissions: List<String>? = null,
    val metadata: Map<String, Any>? = null,
    val unlockAccount: Boolean? = null,
)

data class InviteUserCommand(
    val email: String,
    val name: String? = null,
    val roles: List<String>? = listOf("USER"),
    val permissions: List<String>? = emptyList(),
    val metadata: Map<String, Any>? = null,
    val actionUrl: String? = null,
)

data class WwsInvitedUser(
    val id: UUID,
    val email: String,
    val name: String? = null,
    val status: WwsUserStatus,
    val message: String,
    val devToken: String? = null,
)

data class WwsPage<T : Any>(
    val content: List<T>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val isFirst: Boolean,
    val isLast: Boolean,
)
