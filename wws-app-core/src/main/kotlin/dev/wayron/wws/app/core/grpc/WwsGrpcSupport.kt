package dev.wayron.wws.app.core.grpc

import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.WwsEndpointResolver
import dev.wayron.wws.app.core.context.WwsAuthMode
import dev.wayron.wws.app.core.context.WwsCallScope
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.exception.WwsConfigurationException
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.stub.AbstractStub
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object WwsGrpcCallOptions {
    val CALL_SCOPE_KEY: CallOptions.Key<WwsCallScope> = CallOptions.Key.create("wws-app-call-scope")
}

fun <S : AbstractStub<S>> S.withWwsScope(scope: WwsCallScope): S =
    withOption(WwsGrpcCallOptions.CALL_SCOPE_KEY, scope)

fun <S : AbstractStub<S>> S.asWwsApplication(): S {
    val current = callOptions.getOption(WwsGrpcCallOptions.CALL_SCOPE_KEY) ?: WwsCallScope.DEFAULT
    return withWwsScope(current.copy(authMode = WwsAuthMode.ApplicationOnly))
}

fun <S : AbstractStub<S>> S.asWwsUser(accessToken: String): S {
    val current = callOptions.getOption(WwsGrpcCallOptions.CALL_SCOPE_KEY) ?: WwsCallScope.DEFAULT
    return withWwsScope(current.copy(authMode = WwsAuthMode.ExplicitUser(accessToken)))
}

fun <S : AbstractStub<S>> S.asWwsUser(principal: WwsUserPrincipal): S {
    val token =
        principal.rawAccessToken?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("WwsUserPrincipal does not contain a rawAccessToken for gRPC propagation")
    return asWwsUser(token)
}

fun <S : AbstractStub<S>> S.withWwsCorrelationId(correlationId: String): S {
    val current = callOptions.getOption(WwsGrpcCallOptions.CALL_SCOPE_KEY) ?: WwsCallScope.DEFAULT
    return withWwsScope(current.copy(correlationId = correlationId))
}

class WwsGrpcClientInterceptor(
    private val config: WwsAppConfig,
    private val requireApiKey: Boolean = true,
) : ClientInterceptor {
    override fun <ReqT : Any?, RespT : Any?> interceptCall(
        method: MethodDescriptor<ReqT, RespT>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<ReqT, RespT> {
        val scope = callOptions.getOption(WwsGrpcCallOptions.CALL_SCOPE_KEY) ?: WwsCallScope.DEFAULT
        val apiKey = config.apiKey?.takeIf { it.isNotBlank() }
        if (requireApiKey && apiKey == null) {
            throw WwsConfigurationException(
                "Missing WWS-Application-Key for gRPC call '${method.fullMethodName}'. Configure 'apiKey' in wwsAppConfig { ... }.",
            )
        }
        val correlationId = scope.resolveCorrelationId()
        val userToken = scope.resolveUserAccessToken()
        val clientIp = scope.resolveClientIp()
        val clientUserAgent = scope.resolveClientUserAgent()

        return object : SimpleForwardingClientCall<ReqT, RespT>(next.newCall(method, callOptions)) {
            override fun start(
                responseListener: Listener<RespT>,
                headers: Metadata,
            ) {
                if (apiKey != null) {
                    headers.put(APPLICATION_KEY_HEADER, apiKey)
                }
                headers.put(REQUEST_ID_HEADER, correlationId)

                if (userToken != null) {
                    val bearer = "Bearer $userToken"
                    headers.put(USER_TOKEN_HEADER, bearer)
                    headers.put(AUTHORIZATION_HEADER, bearer)
                }
                if (clientIp != null) {
                    headers.put(FORWARDED_FOR_HEADER, clientIp)
                }
                if (clientUserAgent != null) {
                    headers.put(CLIENT_USER_AGENT_HEADER, clientUserAgent)
                }
                scope.extraHeaders.forEach { (k, v) ->
                    val metaKey = Metadata.Key.of(k.lowercase(), Metadata.ASCII_STRING_MARSHALLER)
                    headers.put(metaKey, v)
                }

                super.start(responseListener, headers)
            }
        }
    }

    companion object {
        val APPLICATION_KEY_HEADER: Metadata.Key<String> =
            Metadata.Key.of("wws-application-key", Metadata.ASCII_STRING_MARSHALLER)
        val REQUEST_ID_HEADER: Metadata.Key<String> =
            Metadata.Key.of("x-request-id", Metadata.ASCII_STRING_MARSHALLER)
        val USER_TOKEN_HEADER: Metadata.Key<String> =
            Metadata.Key.of("x-user-token", Metadata.ASCII_STRING_MARSHALLER)
        val AUTHORIZATION_HEADER: Metadata.Key<String> =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
        val FORWARDED_FOR_HEADER: Metadata.Key<String> =
            Metadata.Key.of("x-forwarded-for", Metadata.ASCII_STRING_MARSHALLER)
        val CLIENT_USER_AGENT_HEADER: Metadata.Key<String> =
            Metadata.Key.of("x-client-user-agent", Metadata.ASCII_STRING_MARSHALLER)
    }
}

class WwsGrpcChannelFactory(
    private val config: WwsAppConfig,
    private val endpointResolver: WwsEndpointResolver = WwsEndpointResolver(config),
    private val interceptor: WwsGrpcClientInterceptor = WwsGrpcClientInterceptor(config),
    private val channelBuilderProvider: (String, Int) -> ManagedChannelBuilder<*> = { host, port ->
        ManagedChannelBuilder.forAddress(host, port)
    },
) : Closeable {
    private val channels = ConcurrentHashMap<String, ManagedChannel>()

    fun channel(serviceName: String): ManagedChannel {
        val key = serviceName.trim().lowercase()
        return channels.computeIfAbsent(key) { name ->
            val resolved = endpointResolver.resolveGrpc(name)
            val builder = channelBuilderProvider(resolved.connectHost, resolved.connectPort)
            if (resolved.usePlaintext) {
                builder.usePlaintext()
            } else {
                builder.useTransportSecurity()
            }
            if (resolved.usesAuthorityOverride) {
                builder.overrideAuthority(resolved.authority)
            }
            builder.intercept(interceptor).build()
        }
    }

    fun <S : AbstractStub<S>> createStub(
        serviceName: String,
        factory: (Channel) -> S,
    ): S = factory(channel(serviceName))

    override fun close() {
        val active = channels.values.toList()
        channels.clear()
        active.forEach { ch ->
            runCatching {
                ch.shutdown()
                if (!ch.awaitTermination(3, TimeUnit.SECONDS)) {
                    ch.shutdownNow()
                }
            }
        }
    }
}
