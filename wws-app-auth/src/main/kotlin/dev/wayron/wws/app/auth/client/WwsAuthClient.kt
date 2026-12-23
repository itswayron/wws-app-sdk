package dev.wayron.wws.app.auth.client

import dev.wayron.wws.app.auth.exception.WwsAuthErrorMapper
import dev.wayron.wws.app.auth.exception.WwsMfaChallengeInternalException
import dev.wayron.wws.app.auth.model.AcceptInviteCommand
import dev.wayron.wws.app.auth.model.AdminUpdateUserCommand
import dev.wayron.wws.app.auth.model.InviteUserCommand
import dev.wayron.wws.app.auth.model.LoginResult
import dev.wayron.wws.app.auth.model.RegisterUserCommand
import dev.wayron.wws.app.auth.model.UpdateApplicationAuthConfigCommand
import dev.wayron.wws.app.auth.model.UpdateUserProfileCommand
import dev.wayron.wws.app.auth.model.WwsActionMessage
import dev.wayron.wws.app.auth.model.WwsActiveSession
import dev.wayron.wws.app.auth.model.WwsAdminUser
import dev.wayron.wws.app.auth.model.WwsApplicationAuthConfig
import dev.wayron.wws.app.auth.model.WwsAuthSession
import dev.wayron.wws.app.auth.model.WwsInvitedUser
import dev.wayron.wws.app.auth.model.WwsMfaConfirmResult
import dev.wayron.wws.app.auth.model.WwsMfaSetupInfo
import dev.wayron.wws.app.auth.model.WwsPage
import dev.wayron.wws.app.auth.model.WwsUserProfile
import dev.wayron.wws.app.auth.model.WwsUserStatus
import dev.wayron.wws.app.core.context.WwsCallScope
import dev.wayron.wws.app.core.context.WwsScopedClient
import dev.wayron.wws.app.core.http.WwsClient
import dev.wayron.wws.app.core.http.WwsHttpMethod
import dev.wayron.wws.app.core.http.WwsServiceClient
import java.util.UUID

class WwsAuthClient(
    private val serviceClient: WwsServiceClient,
) : WwsScopedClient<WwsAuthClient> {
    constructor(wwsClient: WwsClient) : this(wwsClient.service(SERVICE_NAME))

    init {
        WwsAuthErrorMapper.ensureRegistered()
    }

    override val currentScope: WwsCallScope
        get() = serviceClient.currentScope

    override fun withScope(scope: WwsCallScope): WwsAuthClient =
        WwsAuthClient(serviceClient.withScope(scope))

    /**
     * Coroutine-based async counterpart sharing the exact same transport and call scope.
     */
    val co: WwsAuthAsyncClient by lazy { WwsAuthAsyncClient(serviceClient) }

    val mfa: MfaOperations by lazy { MfaOperations(serviceClient) }
    val me: ProfileOperations by lazy { ProfileOperations(serviceClient) }
    val sessions: SessionOperations by lazy { SessionOperations(serviceClient) }
    val config: ConfigOperations by lazy { ConfigOperations(serviceClient.asApplication()) }
    val admin: AdminOperations by lazy { AdminOperations(serviceClient.asApplication()) }

    fun login(
        email: String,
        password: String,
    ): LoginResult =
        try {
            val session =
                serviceClient.asApplication().post<WwsAuthSession>(
                    path = "/v1/auth/login",
                    body = mapOf("email" to email, "password" to password),
                )
            LoginResult.Authenticated(session)
        } catch (mfaChallenge: WwsMfaChallengeInternalException) {
            LoginResult.MfaRequired(
                mfaToken = mfaChallenge.mfaToken,
                expiresInSeconds = mfaChallenge.expiresInSeconds,
            )
        }

    fun register(command: RegisterUserCommand): WwsAuthSession =
        serviceClient.asApplication().post("/v1/auth/register", command)

    fun acceptInvite(command: AcceptInviteCommand): WwsAuthSession =
        serviceClient.asApplication().post("/v1/auth/accept-invite", command)

    fun refresh(refreshToken: String): WwsAuthSession =
        serviceClient.asApplication().post(
            path = "/v1/auth/refresh",
            body = mapOf("refreshToken" to refreshToken),
        )

    fun logout() {
        serviceClient.executeUnit(WwsHttpMethod.POST, "/v1/auth/logout")
    }

    fun changePassword(
        currentPassword: String,
        newPassword: String,
    ) {
        serviceClient.executeUnit(
            method = WwsHttpMethod.POST,
            path = "/v1/auth/change-password",
            body = mapOf("currentPassword" to currentPassword, "newPassword" to newPassword),
        )
    }

    fun forgotPassword(email: String): WwsActionMessage =
        serviceClient.asApplication().post(
            path = "/v1/auth/forgot-password",
            body = mapOf("email" to email),
        )

    fun resetPassword(
        token: String,
        newPassword: String,
    ): WwsActionMessage =
        serviceClient.asApplication().post(
            path = "/v1/auth/reset-password",
            body = mapOf("token" to token, "newPassword" to newPassword),
        )

    fun verifyEmail(token: String): WwsActionMessage =
        serviceClient.asApplication().post(
            path = "/v1/auth/verify-email",
            body = mapOf("token" to token),
        )

    class MfaOperations internal constructor(
        private val client: WwsServiceClient,
    ) {
        fun verifyChallenge(
            mfaToken: String,
            code: String,
        ): WwsAuthSession =
            client.asApplication().post(
                path = "/v1/auth/mfa/verify",
                body = mapOf("mfaToken" to mfaToken, "code" to code),
            )

        fun setup(): WwsMfaSetupInfo = client.post("/v1/auth/mfa/setup")

        fun confirm(code: String): WwsMfaConfirmResult =
            client.post(
                path = "/v1/auth/mfa/confirm",
                body = mapOf("code" to code),
            )

        fun disable(password: String): WwsActionMessage =
            client.post(
                path = "/v1/auth/mfa/disable",
                body = mapOf("password" to password),
            )
    }

    class ProfileOperations internal constructor(
        private val client: WwsServiceClient,
    ) {
        fun get(): WwsUserProfile = client.get("/v1/auth/me")

        fun update(command: UpdateUserProfileCommand): WwsUserProfile =
            client.patch("/v1/auth/me", command)

        fun update(
            name: String? = null,
            metadata: Map<String, Any>? = null,
        ): WwsUserProfile = update(UpdateUserProfileCommand(name = name, metadata = metadata))
    }

    class SessionOperations internal constructor(
        private val client: WwsServiceClient,
    ) {
        fun list(): List<WwsActiveSession> = client.get("/v1/auth/sessions")

        fun revoke(sessionId: UUID): WwsActionMessage =
            client.execute(
                method = WwsHttpMethod.DELETE,
                path = "/v1/auth/sessions/$sessionId",
                responseType = client.javaTypeOf<WwsActionMessage>(),
            )

        fun revokeAllOthers(): WwsActionMessage =
            client.post("/v1/auth/sessions/revoke-all")
    }

    class ConfigOperations internal constructor(
        private val appClient: WwsServiceClient,
    ) {
        fun get(): WwsApplicationAuthConfig = appClient.get("/v1/auth/config")

        fun update(command: UpdateApplicationAuthConfigCommand): WwsApplicationAuthConfig =
            appClient.put("/v1/auth/config", command)
    }

    class AdminOperations internal constructor(
        appClient: WwsServiceClient,
    ) {
        val users: AdminUserOperations = AdminUserOperations(appClient)
    }

    class AdminUserOperations internal constructor(
        private val appClient: WwsServiceClient,
    ) {
        fun list(
            search: String? = null,
            status: WwsUserStatus? = null,
            page: Int = 0,
            size: Int = 20,
            sortBy: String = "createdAt",
            sortDir: String = "DESC",
        ): WwsPage<WwsAdminUser> =
            appClient.get(
                path = "/v1/auth/admin/users",
                queryParams =
                    mapOf(
                        "search" to search,
                        "status" to status?.name,
                        "page" to page.toString(),
                        "size" to size.toString(),
                        "sortBy" to sortBy,
                        "sortDir" to sortDir,
                    ),
            )

        fun getById(userId: UUID): WwsAdminUser =
            appClient.get("/v1/auth/admin/users/$userId")

        fun invite(command: InviteUserCommand): WwsInvitedUser =
            appClient.post("/v1/auth/admin/users/invite", command)

        fun resendInvite(userId: UUID): WwsActionMessage =
            appClient.post("/v1/auth/admin/users/$userId/resend-invite")

        fun update(
            userId: UUID,
            command: AdminUpdateUserCommand,
        ): WwsAdminUser = appClient.patch("/v1/auth/admin/users/$userId", command)

        fun delete(userId: UUID) {
            appClient.delete("/v1/auth/admin/users/$userId")
        }

        fun sendPasswordReset(userId: UUID): WwsActionMessage =
            appClient.post("/v1/auth/admin/users/$userId/send-reset-password")
    }

    companion object {
        const val SERVICE_NAME = "auth"
    }
}

class WwsAuthAsyncClient(
    private val serviceClient: WwsServiceClient,
) : WwsScopedClient<WwsAuthAsyncClient> {
    constructor(wwsClient: WwsClient) : this(wwsClient.service(WwsAuthClient.SERVICE_NAME))

    init {
        WwsAuthErrorMapper.ensureRegistered()
    }

    override val currentScope: WwsCallScope
        get() = serviceClient.currentScope

    override fun withScope(scope: WwsCallScope): WwsAuthAsyncClient =
        WwsAuthAsyncClient(serviceClient.withScope(scope))

    val mfa: AsyncMfaOperations by lazy { AsyncMfaOperations(serviceClient) }
    val me: AsyncProfileOperations by lazy { AsyncProfileOperations(serviceClient) }
    val sessions: AsyncSessionOperations by lazy { AsyncSessionOperations(serviceClient) }
    val config: AsyncConfigOperations by lazy { AsyncConfigOperations(serviceClient.asApplication()) }
    val admin: AsyncAdminOperations by lazy { AsyncAdminOperations(serviceClient.asApplication()) }

    suspend fun login(
        email: String,
        password: String,
    ): LoginResult =
        try {
            val session =
                serviceClient.asApplication().postAsync<WwsAuthSession>(
                    path = "/v1/auth/login",
                    body = mapOf("email" to email, "password" to password),
                )
            LoginResult.Authenticated(session)
        } catch (mfaChallenge: WwsMfaChallengeInternalException) {
            LoginResult.MfaRequired(
                mfaToken = mfaChallenge.mfaToken,
                expiresInSeconds = mfaChallenge.expiresInSeconds,
            )
        }

    suspend fun register(command: RegisterUserCommand): WwsAuthSession =
        serviceClient.asApplication().postAsync("/v1/auth/register", command)

    suspend fun acceptInvite(command: AcceptInviteCommand): WwsAuthSession =
        serviceClient.asApplication().postAsync("/v1/auth/accept-invite", command)

    suspend fun refresh(refreshToken: String): WwsAuthSession =
        serviceClient.asApplication().postAsync(
            path = "/v1/auth/refresh",
            body = mapOf("refreshToken" to refreshToken),
        )

    suspend fun logout() {
        serviceClient.executeUnitAsync(WwsHttpMethod.POST, "/v1/auth/logout")
    }

    suspend fun changePassword(
        currentPassword: String,
        newPassword: String,
    ) {
        serviceClient.executeUnitAsync(
            method = WwsHttpMethod.POST,
            path = "/v1/auth/change-password",
            body = mapOf("currentPassword" to currentPassword, "newPassword" to newPassword),
        )
    }

    suspend fun forgotPassword(email: String): WwsActionMessage =
        serviceClient.asApplication().postAsync(
            path = "/v1/auth/forgot-password",
            body = mapOf("email" to email),
        )

    suspend fun resetPassword(
        token: String,
        newPassword: String,
    ): WwsActionMessage =
        serviceClient.asApplication().postAsync(
            path = "/v1/auth/reset-password",
            body = mapOf("token" to token, "newPassword" to newPassword),
        )

    suspend fun verifyEmail(token: String): WwsActionMessage =
        serviceClient.asApplication().postAsync(
            path = "/v1/auth/verify-email",
            body = mapOf("token" to token),
        )

    class AsyncMfaOperations internal constructor(
        private val client: WwsServiceClient,
    ) {
        suspend fun verifyChallenge(
            mfaToken: String,
            code: String,
        ): WwsAuthSession =
            client.asApplication().postAsync(
                path = "/v1/auth/mfa/verify",
                body = mapOf("mfaToken" to mfaToken, "code" to code),
            )

        suspend fun setup(): WwsMfaSetupInfo = client.postAsync("/v1/auth/mfa/setup")

        suspend fun confirm(code: String): WwsMfaConfirmResult =
            client.postAsync(
                path = "/v1/auth/mfa/confirm",
                body = mapOf("code" to code),
            )

        suspend fun disable(password: String): WwsActionMessage =
            client.postAsync(
                path = "/v1/auth/mfa/disable",
                body = mapOf("password" to password),
            )
    }

    class AsyncProfileOperations internal constructor(
        private val client: WwsServiceClient,
    ) {
        suspend fun get(): WwsUserProfile = client.getAsync("/v1/auth/me")

        suspend fun update(command: UpdateUserProfileCommand): WwsUserProfile =
            client.patchAsync("/v1/auth/me", command)
    }

    class AsyncSessionOperations internal constructor(
        private val client: WwsServiceClient,
    ) {
        suspend fun list(): List<WwsActiveSession> = client.getAsync("/v1/auth/sessions")

        suspend fun revoke(sessionId: UUID): WwsActionMessage =
            client.executeAsync(
                method = WwsHttpMethod.DELETE,
                path = "/v1/auth/sessions/$sessionId",
                responseType = client.javaTypeOf<WwsActionMessage>(),
            )

        suspend fun revokeAllOthers(): WwsActionMessage =
            client.postAsync("/v1/auth/sessions/revoke-all")
    }

    class AsyncConfigOperations internal constructor(
        private val appClient: WwsServiceClient,
    ) {
        suspend fun get(): WwsApplicationAuthConfig = appClient.getAsync("/v1/auth/config")

        suspend fun update(command: UpdateApplicationAuthConfigCommand): WwsApplicationAuthConfig =
            appClient.putAsync("/v1/auth/config", command)
    }

    class AsyncAdminOperations internal constructor(
        appClient: WwsServiceClient,
    ) {
        val users: AsyncAdminUserOperations = AsyncAdminUserOperations(appClient)
    }

    class AsyncAdminUserOperations internal constructor(
        private val appClient: WwsServiceClient,
    ) {
        suspend fun list(
            search: String? = null,
            status: WwsUserStatus? = null,
            page: Int = 0,
            size: Int = 20,
            sortBy: String = "createdAt",
            sortDir: String = "DESC",
        ): WwsPage<WwsAdminUser> =
            appClient.getAsync(
                path = "/v1/auth/admin/users",
                queryParams =
                    mapOf(
                        "search" to search,
                        "status" to status?.name,
                        "page" to page.toString(),
                        "size" to size.toString(),
                        "sortBy" to sortBy,
                        "sortDir" to sortDir,
                    ),
            )

        suspend fun getById(userId: UUID): WwsAdminUser =
            appClient.getAsync("/v1/auth/admin/users/$userId")

        suspend fun invite(command: InviteUserCommand): WwsInvitedUser =
            appClient.postAsync("/v1/auth/admin/users/invite", command)

        suspend fun resendInvite(userId: UUID): WwsActionMessage =
            appClient.postAsync("/v1/auth/admin/users/$userId/resend-invite")

        suspend fun update(
            userId: UUID,
            command: AdminUpdateUserCommand,
        ): WwsAdminUser = appClient.patchAsync("/v1/auth/admin/users/$userId", command)

        suspend fun delete(userId: UUID) {
            appClient.deleteAsync("/v1/auth/admin/users/$userId")
        }

        suspend fun sendPasswordReset(userId: UUID): WwsActionMessage =
            appClient.postAsync("/v1/auth/admin/users/$userId/send-reset-password")
    }
}
