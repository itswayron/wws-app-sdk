package dev.wayron.wws.app.core.jwt

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSVerifier
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.WwsEndpointResolver
import dev.wayron.wws.app.core.context.WwsCallScope
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.exception.WwsApplicationMismatchException
import dev.wayron.wws.app.core.exception.WwsTokenExpiredException
import dev.wayron.wws.app.core.exception.WwsUnauthorizedUserException
import dev.wayron.wws.app.core.http.WwsHttpMethod
import dev.wayron.wws.app.core.http.WwsHttpRequest
import dev.wayron.wws.app.core.http.WwsHttpTransport
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

fun interface WwsUserTokenVerifier {
    fun verify(rawToken: String): WwsUserPrincipal
}

class WwsJwksKeyResolver(
    private val jwksUrl: String,
    private val hostHeaderOverride: String? = null,
    private val transport: WwsHttpTransport? = null,
    private val cacheTtlMillis: Long = 5 * 60 * 1000L,
    private val refreshCooldownMillis: Long = 10_000L,
    private val connectTimeoutMillis: Int = 3_000,
    private val readTimeoutMillis: Int = 3_000,
    private val jwkSetLoader: ((String) -> JWKSet)? = null,
) {
    private val log = LoggerFactory.getLogger(WwsJwksKeyResolver::class.java)
    private val keyCache = ConcurrentHashMap<String, RSAKey>()
    private val lastFetchMillis = AtomicLong(0L)
    private val fetchLock = Any()

    fun resolveVerifier(
        keyId: String?,
        forceRefresh: Boolean = false,
    ): JWSVerifier? {
        val rsaKey = resolveRsaKey(keyId, forceRefresh) ?: return null
        return try {
            RSASSAVerifier(rsaKey.toRSAPublicKey())
        } catch (ex: Exception) {
            log.error("Failed to build RSASSAVerifier for kid='{}': {}", keyId, ex.message)
            null
        }
    }

    fun preloadKeys(vararg keys: RSAKey) {
        keys.forEach { key ->
            val kid = key.keyID ?: DEFAULT_KEY_ID
            keyCache[kid] = key
        }
        lastFetchMillis.set(System.currentTimeMillis())
    }

    private fun resolveRsaKey(
        keyId: String?,
        forceRefresh: Boolean,
    ): RSAKey? {
        val now = System.currentTimeMillis()
        val lastFetch = lastFetchMillis.get()
        val cacheValid = (now - lastFetch) < cacheTtlMillis

        if (!forceRefresh && cacheValid) {
            lookupCached(keyId)?.let { return it }
        }

        if (lastFetch > 0L && (now - lastFetch) < refreshCooldownMillis) {
            return lookupCached(keyId)
        }

        synchronized(fetchLock) {
            val refreshedLastFetch = lastFetchMillis.get()
            val refreshedNow = System.currentTimeMillis()
            if (!forceRefresh && (refreshedNow - refreshedLastFetch) < cacheTtlMillis) {
                lookupCached(keyId)?.let { return it }
            }
            if (refreshedLastFetch > 0L && (refreshedNow - refreshedLastFetch) < refreshCooldownMillis) {
                return lookupCached(keyId)
            }

            try {
                val jwkSet = loadRemoteJwkSet()
                for (jwk in jwkSet.keys) {
                    if (jwk is RSAKey) {
                        val kid = jwk.keyID ?: DEFAULT_KEY_ID
                        keyCache[kid] = jwk
                    }
                }
                lastFetchMillis.set(refreshedNow)
            } catch (ex: Exception) {
                log.debug("Could not fetch remote JWKS from {}: {}", jwksUrl, ex.message)
            }
        }

        return lookupCached(keyId)
    }

    private fun loadRemoteJwkSet(): JWKSet {
        if (jwkSetLoader != null) {
            return jwkSetLoader.invoke(jwksUrl)
        }
        if (transport != null) {
            val extraHeaders =
                if (!hostHeaderOverride.isNullOrBlank()) {
                    mapOf("Host" to hostHeaderOverride)
                } else {
                    emptyMap()
                }
            val resp =
                transport.execute(
                    WwsHttpRequest(
                        serviceName = "auth",
                        method = WwsHttpMethod.GET,
                        path = "/.well-known/jwks.json",
                        headers = extraHeaders,
                        scope = WwsCallScope.DEFAULT.copy(authMode = dev.wayron.wws.app.core.context.WwsAuthMode.ApplicationOnly),
                        requireApiKey = false,
                        explicitUrl = jwksUrl,
                    ),
                )
            if (resp.isSuccessful && !resp.body.isNullOrBlank()) {
                return JWKSet.parse(resp.body)
            }
            throw IllegalStateException("JWKS endpoint returned HTTP ${resp.statusCode}")
        }
        return JWKSet.load(
            URI.create(jwksUrl).toURL(),
            connectTimeoutMillis,
            readTimeoutMillis,
            0,
        )
    }

    private fun lookupCached(keyId: String?): RSAKey? =
        if (!keyId.isNullOrBlank()) {
            keyCache[keyId]
        } else {
            keyCache[DEFAULT_KEY_ID] ?: keyCache.values.firstOrNull()
        }

    companion object {
        private const val DEFAULT_KEY_ID = "default"
    }
}

class JwksWwsUserVerifier(
    private val config: WwsAppConfig,
    private val jwksKeyResolver: WwsJwksKeyResolver,
    private val clock: () -> Instant = { Instant.now() },
) : WwsUserTokenVerifier {
    constructor(
        config: WwsAppConfig,
        transport: WwsHttpTransport? = null,
        endpointResolver: WwsEndpointResolver = WwsEndpointResolver(config),
    ) : this(
        config = config,
        jwksKeyResolver =
            run {
                val (jwksUrl, hostHeader) = endpointResolver.resolveJwksTarget()
                WwsJwksKeyResolver(
                    jwksUrl = jwksUrl,
                    hostHeaderOverride = hostHeader,
                    transport = transport,
                    cacheTtlMillis = config.userAuth.jwksCacheTtlMillis,
                    refreshCooldownMillis = config.userAuth.jwksRefreshCooldownMillis,
                    connectTimeoutMillis = config.http.connectTimeoutMillis.toInt(),
                    readTimeoutMillis = config.http.readTimeoutMillis.toInt(),
                )
            },
    )

    private val log = LoggerFactory.getLogger(JwksWwsUserVerifier::class.java)

    override fun verify(rawToken: String): WwsUserPrincipal {
        val cleanToken = WwsCallScope.stripBearer(rawToken)
        if (cleanToken.isBlank()) {
            throw WwsUnauthorizedUserException("Blank end-user access token")
        }

        val signedJwt =
            try {
                SignedJWT.parse(cleanToken)
            } catch (_: Exception) {
                throw WwsUnauthorizedUserException("Malformed end-user access token")
            }

        val alg = signedJwt.header.algorithm
        if (alg !in SUPPORTED_ALGORITHMS) {
            throw WwsUnauthorizedUserException("Unsupported end-user token algorithm: $alg")
        }

        val keyId = signedJwt.header.keyID
        var verifier = jwksKeyResolver.resolveVerifier(keyId, forceRefresh = false)
        var valid = verifier != null && verifySignature(signedJwt, verifier)

        if (!valid) {
            verifier = jwksKeyResolver.resolveVerifier(keyId, forceRefresh = true)
            valid = verifier != null && verifySignature(signedJwt, verifier)
        }

        if (!valid) {
            throw WwsUnauthorizedUserException("Invalid end-user token signature")
        }

        val claims = signedJwt.jwtClaimsSet
        val expectedIssuer = config.userAuth.expectedIssuer
        if (expectedIssuer.isNotBlank() && claims.issuer != expectedIssuer) {
            throw WwsUnauthorizedUserException("Unexpected end-user token issuer '${claims.issuer}'")
        }

        if (claims.getStringClaim("type") == "mfa_pending") {
            throw WwsUnauthorizedUserException("MFA pending challenge token cannot be used as an access token")
        }

        val tenantId =
            claims.getStringClaim("tenantId")?.takeIf { it.isNotBlank() }
                ?: throw WwsUnauthorizedUserException("Missing tenantId claim in end-user token")
        val applicationId =
            claims.getStringClaim("applicationId")?.takeIf { it.isNotBlank() }
                ?: throw WwsUnauthorizedUserException("Missing applicationId claim in end-user token")

        if (config.userAuth.enforceApplicationMatch && !config.applicationId.isNullOrBlank()) {
            if (applicationId != config.applicationId) {
                throw WwsApplicationMismatchException(
                    "Token applicationId '$applicationId' does not match configured application '${config.applicationId}'",
                )
            }
        }

        if (config.userAuth.enforceTenantMatch && !config.tenantId.isNullOrBlank()) {
            if (tenantId != config.tenantId) {
                throw WwsApplicationMismatchException(
                    "Token tenantId '$tenantId' does not match configured tenant '${config.tenantId}'",
                )
            }
        }

        val exp = claims.expirationTime?.toInstant()
        val nowMinusSkew = clock().minusSeconds(config.userAuth.clockSkewSeconds)
        if (exp == null || exp.isBefore(nowMinusSkew)) {
            throw WwsTokenExpiredException()
        }

        val subject = claims.subject ?: throw WwsUnauthorizedUserException("Missing subject claim in end-user token")
        val userId =
            try {
                UUID.fromString(subject)
            } catch (_: Exception) {
                throw WwsUnauthorizedUserException("Invalid user ID in end-user token")
            }

        val email =
            claims.getStringClaim("email")?.takeIf { it.isNotBlank() }
                ?: throw WwsUnauthorizedUserException("Missing email claim in end-user token")

        val sessionId =
            claims.getStringClaim("sessionId")?.let {
                runCatching { UUID.fromString(it) }.getOrNull()
            }

        return WwsUserPrincipal(
            userId = userId,
            email = email,
            tenantId = tenantId,
            applicationId = applicationId,
            displayName = claims.getStringClaim("name"),
            roles = claims.getStringListClaim("roles") ?: emptyList(),
            permissions = claims.getStringListClaim("permissions") ?: emptyList(),
            emailVerified = claims.getBooleanClaim("emailVerified") ?: false,
            mfaEnabled = claims.getBooleanClaim("mfaEnabled") ?: false,
            sessionId = sessionId,
            rawAccessToken = cleanToken,
        )
    }

    private fun verifySignature(
        signedJwt: SignedJWT,
        verifier: JWSVerifier,
    ): Boolean =
        try {
            signedJwt.verify(verifier)
        } catch (ex: Exception) {
            log.debug("End-user JWT signature verification threw exception: {}", ex.message)
            false
        }

    companion object {
        private val SUPPORTED_ALGORITHMS =
            setOf(
                JWSAlgorithm.RS256,
                JWSAlgorithm.RS384,
                JWSAlgorithm.RS512,
                JWSAlgorithm.PS256,
                JWSAlgorithm.PS384,
                JWSAlgorithm.PS512,
            )
    }
}
