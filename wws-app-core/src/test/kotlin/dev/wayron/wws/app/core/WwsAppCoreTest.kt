package dev.wayron.wws.app.core

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import dev.wayron.wws.app.core.annotation.RequireWwsUser
import dev.wayron.wws.app.core.config.WwsEndpointResolver
import dev.wayron.wws.app.core.config.wwsAppConfig
import dev.wayron.wws.app.core.context.WwsRequestMetadata
import dev.wayron.wws.app.core.context.WwsRequestMetadataContext
import dev.wayron.wws.app.core.context.WwsUserContext
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.exception.WwsApplicationMismatchException
import dev.wayron.wws.app.core.exception.WwsEmailVerificationRequiredException
import dev.wayron.wws.app.core.exception.WwsForbiddenUserException
import dev.wayron.wws.app.core.exception.WwsInvalidApplicationKeyException
import dev.wayron.wws.app.core.exception.WwsPermissionDeniedException
import dev.wayron.wws.app.core.exception.WwsRateLimitException
import dev.wayron.wws.app.core.exception.WwsTokenExpiredException
import dev.wayron.wws.app.core.exception.WwsUnauthorizedUserException
import dev.wayron.wws.app.core.grpc.WwsGrpcClientInterceptor
import dev.wayron.wws.app.core.grpc.asWwsApplication
import dev.wayron.wws.app.core.grpc.asWwsUser
import dev.wayron.wws.app.core.http.ApacheWwsHttpTransport
import dev.wayron.wws.app.core.http.WwsClient
import dev.wayron.wws.app.core.http.WwsHttpRequest
import dev.wayron.wws.app.core.http.WwsHttpResponse
import dev.wayron.wws.app.core.http.WwsHttpTransport
import dev.wayron.wws.app.core.jwt.JwksWwsUserVerifier
import io.grpc.CallOptions
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.ServerServiceDefinition
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.AbstractBlockingStub
import io.grpc.stub.ClientCalls
import io.grpc.stub.ServerCalls
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class WwsAppCoreTest {
    private val rsaKey1: RSAKey = RSAKeyGenerator(2048).keyID("kid-1").generate()
    private val rsaKey2: RSAKey = RSAKeyGenerator(2048).keyID("kid-2").generate()

    data class EchoPayload(
        val greeting: String,
        val count: Int,
    )

    @Test
    fun `wwsAppConfig DSL and endpoint resolver support direct domain and ingressUri host-authority override`() {
        val prodConfig =
            wwsAppConfig {
                apiKey = "wws_live_123"
                baseDomain = "wayron.dev"
            }
        assertEquals("https", prodConfig.scheme)
        val prodResolver = WwsEndpointResolver(prodConfig)
        val prodAuthHttp = prodResolver.resolveHttp("auth")
        assertEquals("https://auth.wayron.dev", prodAuthHttp.connectBaseUri)
        assertEquals("auth.wayron.dev", prodAuthHttp.virtualHostHeader)
        assertFalse(prodAuthHttp.usesIngressOverride)

        val prodFilesGrpc = prodResolver.resolveGrpc("files")
        assertEquals("files.wayron.dev", prodFilesGrpc.connectHost)
        assertEquals(443, prodFilesGrpc.connectPort)
        assertEquals("files.wayron.dev", prodFilesGrpc.authority)
        assertFalse(prodFilesGrpc.usePlaintext)
        assertFalse(prodFilesGrpc.usesAuthorityOverride)

        val dockerConfig =
            wwsAppConfig {
                apiKey = "wws_local_123"
                baseDomain = "wws.local"
                ingressUri = "http://gateway:9080"
            }
        assertEquals("http", dockerConfig.scheme)
        val dockerResolver = WwsEndpointResolver(dockerConfig)
        val dockerMailHttp = dockerResolver.resolveHttp("mail")
        assertEquals("http://gateway:9080", dockerMailHttp.connectBaseUri)
        assertEquals("mail.wws.local", dockerMailHttp.virtualHostHeader)
        assertTrue(dockerMailHttp.usesIngressOverride)

        val dockerMailGrpc = dockerResolver.resolveGrpc("mail")
        assertEquals("gateway", dockerMailGrpc.connectHost)
        assertEquals(9080, dockerMailGrpc.connectPort)
        assertEquals("mail.wws.local", dockerMailGrpc.authority)
        assertTrue(dockerMailGrpc.usePlaintext)
        assertTrue(dockerMailGrpc.usesAuthorityOverride)

        val (jwksUrl, jwksHost) = dockerResolver.resolveJwksTarget()
        assertEquals("http://gateway:9080/.well-known/jwks.json", jwksUrl)
        assertEquals("auth.wws.local", jwksHost)
    }

    @Test
    fun `ApacheWwsHttpTransport sends Host override, application key, contextual user token and retries 429 on GET`() {
        val getAttempts = AtomicInteger(0)
        val postAttempts = AtomicInteger(0)
        val capturedHost = AtomicReference<String>()
        val capturedApiKey = AtomicReference<String>()
        val capturedUserToken = AtomicReference<String>()
        val capturedForwardedFor = AtomicReference<String>()
        val capturedUserAgent = AtomicReference<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/items") { exchange ->
            capturedHost.set(exchange.requestHeaders.getFirst("Host"))
            capturedApiKey.set(exchange.requestHeaders.getFirst("WWS-Application-Key"))
            capturedUserToken.set(exchange.requestHeaders.getFirst("X-User-Token"))
            capturedForwardedFor.set(exchange.requestHeaders.getFirst("X-Forwarded-For"))
            capturedUserAgent.set(exchange.requestHeaders.getFirst("User-Agent"))

            if (exchange.requestMethod == "GET") {
                val n = getAttempts.incrementAndGet()
                if (n == 1) {
                    exchange.responseHeaders.add("Retry-After", "0")
                    val err = """{"type":"TOO_MANY_REQUESTS","message":"Slow down","status":429,"error":"Too Many Requests"}""".toByteArray()
                    exchange.sendResponseHeaders(429, err.size.toLong())
                    exchange.responseBody.use { it.write(err) }
                } else {
                    val ok = """{"greeting":"hello","count":42}""".toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, ok.size.toLong())
                    exchange.responseBody.use { it.write(ok) }
                }
            } else {
                postAttempts.incrementAndGet()
                val err = """{"type":"SERVICE_UNAVAILABLE","message":"Down","status":503,"error":"Service Unavailable"}""".toByteArray()
                exchange.sendResponseHeaders(503, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            }
        }
        server.start()

        try {
            val port = server.address.port
            val config =
                wwsAppConfig {
                    apiKey = "wws_test_key_abc"
                    baseDomain = "wws.local"
                    ingressUri = "http://127.0.0.1:$port"
                    http {
                        maxRetries = 2
                        initialBackoffMillis = 10
                        maxBackoffMillis = 30
                    }
                }

            ApacheWwsHttpTransport(config = config, sleeper = {}).use { transport ->
                val client = WwsClient(config = config, transport = transport)
                val principal =
                    WwsUserPrincipal(
                        userId = UUID.randomUUID(),
                        email = "dev@wayron.dev",
                        tenantId = "ten-1",
                        applicationId = "app-1",
                        rawAccessToken = "user-jwt-xyz",
                    )

                WwsRequestMetadataContext.withMetadata(
                    WwsRequestMetadata(
                        correlationId = "corr-999",
                        clientIp = "203.0.113.10",
                        clientUserAgent = "Mozilla/5.0 TestBrowser",
                    ),
                ) {
                    WwsUserContext.withPrincipal(principal) {
                        val dto = client.service("files").get<EchoPayload>("/v1/items")
                        assertEquals("hello", dto.greeting)
                        assertEquals(42, dto.count)
                        assertEquals(2, getAttempts.get())
                        assertEquals("files.wws.local", capturedHost.get())
                        assertEquals("wws_test_key_abc", capturedApiKey.get())
                        assertEquals("Bearer user-jwt-xyz", capturedUserToken.get())
                        assertEquals("203.0.113.10", capturedForwardedFor.get())
                        assertEquals("Mozilla/5.0 TestBrowser", capturedUserAgent.get())

                        // .asApplication() suppresses contextual user token
                        client.asApplication().service("files").get<EchoPayload>("/v1/items")
                        assertNull(capturedUserToken.get())

                        // Non-idempotent POST does NOT retry automatically
                        assertThrows(dev.wayron.wws.app.core.exception.WwsRemoteApiException::class.java) {
                            client.service("files").post<EchoPayload>("/v1/items", mapOf("a" to 1))
                        }
                        assertEquals(1, postAttempts.get())
                    }
                }
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `WwsClient maps ApiError codes and dynamic extraProperties into typed exceptions and works with suspend`() =
        runTest {
            val responses = ArrayDeque<WwsHttpResponse>()
            val fakeTransport =
                object : WwsHttpTransport {
                    override fun execute(request: WwsHttpRequest): WwsHttpResponse = responses.removeFirst()
                }

            val config = wwsAppConfig { apiKey = "wws_key" }
            val client = WwsClient(config = config, transport = fakeTransport)

            responses.addLast(
                WwsHttpResponse(
                    statusCode = 429,
                    body = """{"type":"TOO_MANY_REQUESTS","message":"Quota reached","status":429,"error":"Too Many Requests","limit":100}""",
                    headers = mapOf("Retry-After" to listOf("15")),
                    correlationId = "req-1",
                ),
            )
            val rateEx =
                assertThrows(WwsRateLimitException::class.java) {
                    client.service("mail").get<String>("/v1/ping")
                }
            assertEquals(15L, rateEx.retryAfterSeconds)
            assertEquals(100, rateEx.extraProperties["limit"])

            responses.addLast(
                WwsHttpResponse(
                    statusCode = 401,
                    body = """{"type":"INVALID_API_KEY","message":"Bad key","status":401,"error":"Unauthorized"}""",
                    headers = emptyMap(),
                    correlationId = "req-2",
                ),
            )
            assertThrows(WwsInvalidApplicationKeyException::class.java) {
                client.service("mail").get<String>("/v1/ping")
            }

            responses.addLast(
                WwsHttpResponse(
                    statusCode = 403,
                    body = """{"type":"FORBIDDEN_GATEWAY_PERMISSION","message":"Missing mail:send","status":403,"error":"Forbidden"}""",
                    headers = emptyMap(),
                    correlationId = "req-3",
                ),
            )
            assertThrows(WwsPermissionDeniedException::class.java) {
                client.service("mail").get<String>("/v1/ping")
            }

            responses.addLast(
                WwsHttpResponse(
                    statusCode = 200,
                    body = """{"greeting":"async-ok","count":7}""",
                    headers = emptyMap(),
                    correlationId = "req-4",
                ),
            )
            val asyncDto = client.service("mail").getAsync<EchoPayload>("/v1/ping")
            assertEquals("async-ok", asyncDto.greeting)
            assertEquals(7, asyncDto.count)
        }

    @Test
    fun `JwksWwsUserVerifier verifies RS256, rotates kid via transport, rejects expired, mfa_pending, and app mismatch`() {
        var activeJwkSet = JWKSet(rsaKey1.toPublicJWK())
        val jwksFetchHost = AtomicReference<String>()
        val transport =
            object : WwsHttpTransport {
                override fun execute(request: WwsHttpRequest): WwsHttpResponse {
                    jwksFetchHost.set(request.headers["Host"])
                    return WwsHttpResponse(
                        statusCode = 200,
                        body = activeJwkSet.toString(),
                        headers = mapOf("Content-Type" to listOf("application/json")),
                        correlationId = "jwks-req",
                    )
                }
            }

        val config =
            wwsAppConfig {
                apiKey = "wws_key"
                applicationId = "app-erp"
                tenantId = "ten-wayron"
                baseDomain = "wws.local"
                ingressUri = "http://gateway:9080"
                userAuth {
                    clockSkewSeconds = 5
                    jwksRefreshCooldownMillis = 0
                }
            }

        val verifier = JwksWwsUserVerifier(config = config, transport = transport)

        val validToken = signUserJwt(rsaKey1, appId = "app-erp", tenantId = "ten-wayron", roles = listOf("ADMIN"), permissions = listOf("erp:write"))
        val principal = verifier.verify("Bearer $validToken")
        assertEquals("auth.wws.local", jwksFetchHost.get())
        assertEquals("app-erp", principal.applicationId)
        assertTrue(principal.hasRole("ROLE_ADMIN"))
        assertTrue(principal.hasPermission("erp:write"))
        assertEquals(validToken, principal.rawAccessToken)

        // Key rotation to kid-2 triggers automatic refresh
        activeJwkSet = JWKSet(listOf(rsaKey1.toPublicJWK(), rsaKey2.toPublicJWK()))
        val rotatedToken = signUserJwt(rsaKey2, appId = "app-erp", tenantId = "ten-wayron")
        val rotatedPrincipal = verifier.verify(rotatedToken)
        assertEquals("user@wayron.dev", rotatedPrincipal.email)

        // Expired token throws distinct WwsTokenExpiredException
        val expiredToken = signUserJwt(rsaKey2, appId = "app-erp", tenantId = "ten-wayron", ttlSeconds = -60)
        assertThrows(WwsTokenExpiredException::class.java) {
            verifier.verify(expiredToken)
        }

        // MFA challenge token is rejected
        val mfaPendingToken = signUserJwt(rsaKey2, appId = "app-erp", tenantId = "ten-wayron", tokenType = "mfa_pending")
        assertThrows(WwsUnauthorizedUserException::class.java) {
            verifier.verify(mfaPendingToken)
        }

        // Token for another application is rejected with WwsApplicationMismatchException
        val wrongAppToken = signUserJwt(rsaKey2, appId = "app-other", tenantId = "ten-wayron")
        assertThrows(WwsApplicationMismatchException::class.java) {
            verifier.verify(wrongAppToken)
        }

        // @RequireWwsUser enforcement checks emailVerified, mfa, roles and permissions
        WwsUserContext.withPrincipal(principal.copy(emailVerified = false)) {
            assertThrows(WwsEmailVerificationRequiredException::class.java) {
                WwsUserContext.enforceRequirement(RequireWwsUser(requireEmailVerified = true))
            }
        }
        WwsUserContext.withPrincipal(principal) {
            assertThrows(WwsForbiddenUserException::class.java) {
                WwsUserContext.enforceRequirement(RequireWwsUser(permissions = arrayOf("erp:delete")))
            }
        }
    }

    @Test
    fun `WwsGrpcClientInterceptor injects application key, correlation id, and contextual or explicit user metadata`() {
        val stringMarshaller =
            object : MethodDescriptor.Marshaller<String> {
                override fun stream(value: String): InputStream = ByteArrayInputStream(value.toByteArray(Charsets.UTF_8))

                override fun parse(stream: InputStream): String = stream.readBytes().toString(Charsets.UTF_8)
            }
        val methodDesc =
            MethodDescriptor
                .newBuilder<String, String>()
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName("wws.test.EchoService/Ping")
                .setRequestMarshaller(stringMarshaller)
                .setResponseMarshaller(stringMarshaller)
                .build()

        val lastHeaders = AtomicReference<Metadata>()
        val headerCaptureInterceptor =
            object : ServerInterceptor {
                override fun <ReqT : Any?, RespT : Any?> interceptCall(
                    call: ServerCall<ReqT, RespT>,
                    headers: Metadata,
                    next: ServerCallHandler<ReqT, RespT>,
                ): ServerCall.Listener<ReqT> {
                    lastHeaders.set(headers)
                    return next.startCall(call, headers)
                }
            }

        val serviceDef =
            ServerServiceDefinition
                .builder("wws.test.EchoService")
                .addMethod(
                    methodDesc,
                    ServerCalls.asyncUnaryCall { req, observer ->
                        observer.onNext("pong:$req")
                        observer.onCompleted()
                    },
                ).build()

        val serverName = InProcessServerBuilder.generateName()
        val server =
            InProcessServerBuilder
                .forName(serverName)
                .directExecutor()
                .addService(ServerInterceptors.intercept(serviceDef, headerCaptureInterceptor))
                .build()
                .start()

        val config = wwsAppConfig { apiKey = "wws_grpc_key_777" }
        val channel =
            InProcessChannelBuilder
                .forName(serverName)
                .directExecutor()
                .intercept(WwsGrpcClientInterceptor(config))
                .build()

        class TestStub(
            ch: io.grpc.Channel,
            opts: CallOptions = CallOptions.DEFAULT,
        ) : AbstractBlockingStub<TestStub>(ch, opts) {
            override fun build(
                ch: io.grpc.Channel,
                opts: CallOptions,
            ): TestStub = TestStub(ch, opts)

            fun ping(msg: String): String = ClientCalls.blockingUnaryCall(this.channel, methodDesc, this.callOptions, msg)
        }

        try {
            val stub = TestStub(channel)
            val user =
                WwsUserPrincipal(
                    userId = UUID.randomUUID(),
                    email = "grpc@wayron.dev",
                    tenantId = "t1",
                    applicationId = "a1",
                    rawAccessToken = "ctx-jwt-1",
                )

            WwsUserContext.withPrincipal(user) {
                assertEquals("pong:hi", stub.ping("hi"))
                assertEquals("wws_grpc_key_777", lastHeaders.get().get(WwsGrpcClientInterceptor.APPLICATION_KEY_HEADER))
                assertEquals("Bearer ctx-jwt-1", lastHeaders.get().get(WwsGrpcClientInterceptor.USER_TOKEN_HEADER))

                // .asWwsApplication() omits user token
                assertEquals("pong:app", stub.asWwsApplication().ping("app"))
                assertNull(lastHeaders.get().get(WwsGrpcClientInterceptor.USER_TOKEN_HEADER))

                // .asWwsUser(...) overrides contextual user token
                assertEquals("pong:override", stub.asWwsUser("explicit-jwt-2").ping("override"))
                assertEquals("Bearer explicit-jwt-2", lastHeaders.get().get(WwsGrpcClientInterceptor.USER_TOKEN_HEADER))
            }
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    private fun signUserJwt(
        key: RSAKey,
        appId: String,
        tenantId: String,
        ttlSeconds: Long = 3600,
        tokenType: String? = null,
        roles: List<String> = emptyList(),
        permissions: List<String> = emptyList(),
    ): String {
        val now = Instant.now()
        val builder =
            JWTClaimsSet
                .Builder()
                .issuer("wws-auth")
                .subject(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(ttlSeconds)))
                .claim("tenantId", tenantId)
                .claim("applicationId", appId)
                .claim("email", "user@wayron.dev")
                .claim("emailVerified", true)
                .claim("mfaEnabled", false)
                .claim("roles", roles)
                .claim("permissions", permissions)
        tokenType?.let { builder.claim("type", it) }

        return SignedJWT(
            JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(),
            builder.build(),
        ).apply { sign(RSASSASigner(key)) }.serialize()
    }
}
