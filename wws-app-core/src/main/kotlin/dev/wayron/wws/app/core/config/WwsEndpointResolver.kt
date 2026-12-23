package dev.wayron.wws.app.core.config

import java.net.URI

data class ResolvedHttpEndpoint(
    val serviceName: String,
    val connectBaseUri: String,
    val virtualHostHeader: String,
    val usesIngressOverride: Boolean,
) {
    fun buildUri(pathAndQuery: String): String {
        val cleanBase = connectBaseUri.trimEnd('/')
        val cleanPath = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"
        return "$cleanBase$cleanPath"
    }
}

data class ResolvedGrpcEndpoint(
    val serviceName: String,
    val connectHost: String,
    val connectPort: Int,
    val authority: String,
    val usePlaintext: Boolean,
    val usesAuthorityOverride: Boolean,
)

class WwsEndpointResolver(
    private val config: WwsAppConfig,
) {
    fun resolveHttp(serviceName: String): ResolvedHttpEndpoint {
        val normalizedService = normalizeServiceName(serviceName)
        val override = config.serviceOverrides[normalizedService]
        val virtualHost = override?.externalHost ?: "$normalizedService.${config.baseDomain}"

        val explicitBaseUri = override?.baseUri?.takeIf { it.isNotBlank() }
        if (explicitBaseUri != null) {
            val parsed = URI.create(explicitBaseUri)
            val explicitHost = buildHostPort(parsed)
            val needsHostOverride = override.externalHost != null && override.externalHost != explicitHost
            return ResolvedHttpEndpoint(
                serviceName = normalizedService,
                connectBaseUri = explicitBaseUri.trimEnd('/'),
                virtualHostHeader = if (needsHostOverride) override.externalHost else explicitHost,
                usesIngressOverride = needsHostOverride,
            )
        }

        val ingress = config.ingressUri?.takeIf { it.isNotBlank() }
        if (ingress != null) {
            return ResolvedHttpEndpoint(
                serviceName = normalizedService,
                connectBaseUri = ingress.trimEnd('/'),
                virtualHostHeader = virtualHost,
                usesIngressOverride = true,
            )
        }

        return ResolvedHttpEndpoint(
            serviceName = normalizedService,
            connectBaseUri = "${config.scheme}://$virtualHost",
            virtualHostHeader = virtualHost,
            usesIngressOverride = false,
        )
    }

    fun resolveGrpc(serviceName: String): ResolvedGrpcEndpoint {
        val normalizedService = normalizeServiceName(serviceName)
        val override = config.serviceOverrides[normalizedService]
        val virtualHostOnly = (override?.externalHost ?: "$normalizedService.${config.baseDomain}").substringBefore(':')

        if (override?.grpcHost != null) {
            val plaintext = override.grpcPlaintext ?: !config.scheme.equals("https", ignoreCase = true)
            val port = override.grpcPort ?: if (plaintext) 80 else 443
            val authority = override.externalHost?.substringBefore(':') ?: override.grpcHost
            return ResolvedGrpcEndpoint(
                serviceName = normalizedService,
                connectHost = override.grpcHost,
                connectPort = port,
                authority = authority,
                usePlaintext = plaintext,
                usesAuthorityOverride = authority != override.grpcHost,
            )
        }

        val targetUriString =
            override?.baseUri?.takeIf { it.isNotBlank() }
                ?: config.ingressUri?.takeIf { it.isNotBlank() }

        if (targetUriString != null) {
            val parsed = URI.create(targetUriString)
            val scheme = (parsed.scheme ?: config.scheme).lowercase()
            val plaintext = override?.grpcPlaintext ?: (scheme != "https")
            val host = parsed.host ?: throw IllegalArgumentException("Invalid URI host in '$targetUriString'")
            val port = if (parsed.port > 0) parsed.port else if (plaintext) 80 else 443
            val usesOverride = !host.equals(virtualHostOnly, ignoreCase = true)
            return ResolvedGrpcEndpoint(
                serviceName = normalizedService,
                connectHost = host,
                connectPort = port,
                authority = virtualHostOnly,
                usePlaintext = plaintext,
                usesAuthorityOverride = usesOverride,
            )
        }

        val parsedVirtual = URI.create("${config.scheme}://${override?.externalHost ?: virtualHostOnly}")
        val plaintext = override?.grpcPlaintext ?: !config.scheme.equals("https", ignoreCase = true)
        val host = parsedVirtual.host ?: virtualHostOnly
        val port = override?.grpcPort ?: if (parsedVirtual.port > 0) parsedVirtual.port else if (plaintext) 80 else 443
        return ResolvedGrpcEndpoint(
            serviceName = normalizedService,
            connectHost = host,
            connectPort = port,
            authority = virtualHostOnly,
            usePlaintext = plaintext,
            usesAuthorityOverride = false,
        )
    }

    fun resolveJwksTarget(): Pair<String, String?> {
        val explicitJwks = config.userAuth.jwksUrl?.takeIf { it.isNotBlank() }
        if (explicitJwks != null) {
            return explicitJwks to null
        }
        val authEndpoint = resolveHttp("auth")
        val uri = authEndpoint.buildUri("/.well-known/jwks.json")
        val hostHeader = if (authEndpoint.usesIngressOverride) authEndpoint.virtualHostHeader else null
        return uri to hostHeader
    }

    private fun normalizeServiceName(raw: String): String {
        val clean = raw.trim().lowercase()
        require(clean.isNotEmpty()) { "WWS service name must not be blank" }
        return clean
    }

    private fun buildHostPort(uri: URI): String {
        val host = uri.host ?: return uri.authority ?: ""
        return if (uri.port > 0) "$host:${uri.port}" else host
    }
}
