package dev.wayron.wws.app.test

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.wwsAppConfig
import dev.wayron.wws.app.core.jwt.JwksWwsUserVerifier
import dev.wayron.wws.app.core.jwt.WwsJwksKeyResolver
import dev.wayron.wws.app.core.jwt.WwsUserTokenVerifier
import java.time.Instant
import java.util.Date
import java.util.UUID

object WwsAppTestJwtFactory {
    val authRsaKey: RSAKey by lazy {
        RSAKeyGenerator(2048).keyID("test-wws-auth-kid").generate()
    }

    private val authSigner by lazy { RSASSASigner(authRsaKey) }

    fun jwksJson(): String = JWKSet(authRsaKey.toPublicJWK()).toString()

    fun userTokenVerifier(
        config: WwsAppConfig =
            wwsAppConfig {
                apiKey = "wws_test_key"
                userAuth {
                    enforceApplicationMatch = false
                    enforceTenantMatch = false
                    clockSkewSeconds = 0
                }
            },
    ): WwsUserTokenVerifier {
        val resolver =
            WwsJwksKeyResolver("http://localhost/.well-known/jwks.json").apply {
                preloadKeys(authRsaKey.toPublicJWK())
            }
        return JwksWwsUserVerifier(config = config, jwksKeyResolver = resolver)
    }

    fun createUserToken(
        userId: UUID = UUID.randomUUID(),
        email: String = "user@wayron.dev",
        tenantId: String = "test-tenant",
        applicationId: String = "test-app",
        name: String? = "Test User",
        roles: List<String> = emptyList(),
        permissions: List<String> = emptyList(),
        emailVerified: Boolean = true,
        mfaEnabled: Boolean = false,
        sessionId: UUID? = null,
        issuer: String = "wws-auth",
        ttlSeconds: Long = 3600,
        tokenType: String? = null,
    ): String {
        val now = Instant.now()
        val builder =
            JWTClaimsSet
                .Builder()
                .jwtID(UUID.randomUUID().toString())
                .issuer(issuer)
                .subject(userId.toString())
                .audience(applicationId)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(ttlSeconds)))
                .claim("tenantId", tenantId)
                .claim("applicationId", applicationId)
                .claim("email", email)
                .claim("emailVerified", emailVerified)
                .claim("mfaEnabled", mfaEnabled)
                .claim("roles", roles)
                .claim("permissions", permissions)

        name?.let { builder.claim("name", it) }
        sessionId?.let { builder.claim("sessionId", it.toString()) }
        tokenType?.let { builder.claim("type", it) }

        return SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.RS256).keyID(authRsaKey.keyID).build(),
            builder.build(),
        ).apply { sign(authSigner) }.serialize()
    }
}
