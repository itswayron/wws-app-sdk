package dev.wayron.wws.app.spring.autoconfigure

import dev.wayron.wws.app.auth.client.WwsAuthAsyncClient
import dev.wayron.wws.app.auth.client.WwsAuthClient
import dev.wayron.wws.app.core.config.WwsAppConfig
import dev.wayron.wws.app.core.config.WwsEndpointResolver
import dev.wayron.wws.app.core.grpc.WwsGrpcChannelFactory
import dev.wayron.wws.app.core.grpc.WwsGrpcClientInterceptor
import dev.wayron.wws.app.core.http.ApacheWwsHttpTransport
import dev.wayron.wws.app.core.http.WwsClient
import dev.wayron.wws.app.core.http.WwsHttpTransport
import dev.wayron.wws.app.core.http.WwsJson
import dev.wayron.wws.app.core.jwt.JwksWwsUserVerifier
import dev.wayron.wws.app.core.jwt.WwsUserTokenVerifier
import dev.wayron.wws.app.spring.properties.WwsAppProperties
import dev.wayron.wws.app.spring.web.WwsAppAuthenticationFilter
import dev.wayron.wws.app.spring.web.WwsAppAuthorizationInterceptor
import dev.wayron.wws.app.spring.web.WwsAppExceptionHandler
import dev.wayron.wws.app.spring.web.WwsAppRequestContextFilter
import dev.wayron.wws.app.spring.web.WwsSessionCookieManager
import dev.wayron.wws.app.spring.web.WwsUserPrincipalArgumentResolver
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import org.springframework.web.servlet.DispatcherServlet
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter
import tools.jackson.databind.ObjectMapper

@AutoConfiguration
@EnableConfigurationProperties(WwsAppProperties::class)
class WwsAppAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(WwsAppConfig::class)
    fun defaultWwsAppConfig(properties: WwsAppProperties): WwsAppConfig =
        properties.toAppConfig()

    @Bean
    @ConditionalOnMissingBean(WwsEndpointResolver::class)
    fun wwsEndpointResolver(config: WwsAppConfig): WwsEndpointResolver =
        WwsEndpointResolver(config)

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(WwsHttpTransport::class)
    fun wwsHttpTransport(
        config: WwsAppConfig,
        endpointResolver: WwsEndpointResolver,
    ): WwsHttpTransport =
        ApacheWwsHttpTransport(config = config, endpointResolver = endpointResolver)

    @Bean
    @ConditionalOnMissingBean(WwsClient::class)
    fun wwsClient(
        config: WwsAppConfig,
        transport: WwsHttpTransport,
        endpointResolver: WwsEndpointResolver,
        objectMapperProvider: ObjectProvider<ObjectMapper>,
    ): WwsClient =
        WwsClient(
            config = config,
            transport = transport,
            objectMapper = objectMapperProvider.ifAvailable ?: WwsJson.defaultMapper,
            endpointResolver = endpointResolver,
        )

    @Bean
    @ConditionalOnMissingBean(WwsAuthClient::class)
    fun wwsAuthClient(wwsClient: WwsClient): WwsAuthClient =
        WwsAuthClient(wwsClient)

    @Bean
    @ConditionalOnMissingBean(WwsAuthAsyncClient::class)
    fun wwsAuthAsyncClient(wwsClient: WwsClient): WwsAuthAsyncClient =
        WwsAuthAsyncClient(wwsClient)

    @Bean
    @ConditionalOnMissingBean(WwsGrpcClientInterceptor::class)
    fun wwsGrpcClientInterceptor(config: WwsAppConfig): WwsGrpcClientInterceptor =
        WwsGrpcClientInterceptor(config)

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(WwsGrpcChannelFactory::class)
    fun wwsGrpcChannelFactory(
        config: WwsAppConfig,
        endpointResolver: WwsEndpointResolver,
        interceptor: WwsGrpcClientInterceptor,
    ): WwsGrpcChannelFactory =
        WwsGrpcChannelFactory(
            config = config,
            endpointResolver = endpointResolver,
            interceptor = interceptor,
        )

    @Bean
    @ConditionalOnMissingBean(WwsUserTokenVerifier::class)
    fun wwsUserTokenVerifier(
        config: WwsAppConfig,
        transport: WwsHttpTransport,
        endpointResolver: WwsEndpointResolver,
    ): WwsUserTokenVerifier =
        JwksWwsUserVerifier(
            config = config,
            transport = transport,
            endpointResolver = endpointResolver,
        )
}

@AutoConfiguration(after = [WwsAppAutoConfiguration::class])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(DispatcherServlet::class)
class WwsAppWebMvcAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(WwsSessionCookieManager::class)
    fun wwsSessionCookieManager(config: WwsAppConfig): WwsSessionCookieManager =
        WwsSessionCookieManager(config)

    @Bean
    @ConditionalOnMissingBean(WwsAppRequestContextFilter::class)
    fun wwsAppRequestContextFilter(config: WwsAppConfig): WwsAppRequestContextFilter =
        WwsAppRequestContextFilter(config)

    @Bean
    fun wwsAppRequestContextFilterRegistration(
        filter: WwsAppRequestContextFilter,
    ): FilterRegistrationBean<WwsAppRequestContextFilter> =
        FilterRegistrationBean(filter).apply {
            order = Ordered.HIGHEST_PRECEDENCE + 5
        }

    @Bean
    @ConditionalOnMissingBean(WwsAppAuthenticationFilter::class)
    fun wwsAppAuthenticationFilter(
        config: WwsAppConfig,
        userTokenVerifier: WwsUserTokenVerifier,
        cookieManager: WwsSessionCookieManager,
        authClientProvider: ObjectProvider<WwsAuthClient>,
    ): WwsAppAuthenticationFilter =
        WwsAppAuthenticationFilter(
            config = config,
            userTokenVerifier = userTokenVerifier,
            cookieManager = cookieManager,
            authClientProvider = { authClientProvider.ifAvailable },
        )

    @Bean
    @ConditionalOnMissingBean(WwsAppAuthorizationInterceptor::class)
    fun wwsAppAuthorizationInterceptor(): WwsAppAuthorizationInterceptor =
        WwsAppAuthorizationInterceptor()

    @Bean
    @ConditionalOnMissingBean(WwsAppExceptionHandler::class)
    @ConditionalOnProperty(
        prefix = "wws.app.observability",
        name = ["exception-handler-enabled"],
        havingValue = "true",
        matchIfMissing = true,
    )
    fun wwsAppExceptionHandler(config: WwsAppConfig): WwsAppExceptionHandler? =
        if (config.observability.exceptionHandlerEnabled) WwsAppExceptionHandler() else null

    @Bean
    fun wwsAppWebMvcConfigurer(
        config: WwsAppConfig,
        authorizationInterceptor: WwsAppAuthorizationInterceptor,
    ): WebMvcConfigurer =
        object : WebMvcConfigurer {
            override fun addInterceptors(registry: InterceptorRegistry) {
                val patterns = config.observability.excludedPaths.map { "$it/**" } + listOf("/swagger-ui.html", "/**/.well-known/**")
                registry
                    .addInterceptor(authorizationInterceptor)
                    .addPathPatterns("/**")
                    .excludePathPatterns(patterns)
            }
        }

    /**
     * WwsUserPrincipal implements java.security.Principal, so Spring MVC's built-in
     * ServletRequestMethodArgumentResolver would otherwise intercept it first. Prepend our resolver.
     */
    @Bean
    fun wwsAppArgumentResolversPrioritizer(
        adaptersProvider: ObjectProvider<RequestMappingHandlerAdapter>,
    ): SmartInitializingSingleton =
        SmartInitializingSingleton {
            adaptersProvider.orderedStream().forEach { adapter ->
                val current = adapter.argumentResolvers ?: emptyList()
                val sdkResolver = WwsUserPrincipalArgumentResolver()
                adapter.argumentResolvers =
                    listOf(sdkResolver) + current.filterNot { it is WwsUserPrincipalArgumentResolver }
            }
        }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("org.springframework.security.web.SecurityFilterChain")
    class StandaloneServletAuthFilterConfiguration {
        @Bean
        fun standaloneWwsAppAuthFilterRegistration(
            filter: WwsAppAuthenticationFilter,
        ): FilterRegistrationBean<WwsAppAuthenticationFilter> =
            FilterRegistrationBean(filter).apply {
                order = Ordered.HIGHEST_PRECEDENCE + 15
            }
    }
}

@AutoConfiguration(after = [WwsAppAutoConfiguration::class, WwsAppWebMvcAutoConfiguration::class])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(SecurityFilterChain::class, HttpSecurity::class)
class WwsAppSecurityAutoConfiguration {
    @Bean
    fun disableServletRegistrationForWwsAppAuthFilter(
        filter: WwsAppAuthenticationFilter,
    ): FilterRegistrationBean<WwsAppAuthenticationFilter> =
        FilterRegistrationBean(filter).apply { isEnabled = false }

    @Bean
    @ConditionalOnMissingBean(CorsConfigurationSource::class)
    fun wwsAppCorsConfigurationSource(config: WwsAppConfig): CorsConfigurationSource {
        val cors = CorsConfiguration()
        cors.allowedOrigins = config.cors.allowedOrigins
        cors.allowedMethods = config.cors.allowedMethods
        cors.allowedHeaders = config.cors.allowedHeaders
        cors.allowCredentials = config.cors.allowCredentials
        cors.maxAge = config.cors.maxAgeSeconds

        val source = UrlBasedCorsConfigurationSource()
        source.registerCorsConfiguration("/**", cors)
        return source
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain::class)
    fun wwsAppDefaultSecurityFilterChain(
        http: HttpSecurity,
        config: WwsAppConfig,
        corsConfigurationSource: CorsConfigurationSource,
        authenticationFilter: WwsAppAuthenticationFilter,
    ): SecurityFilterChain {
        http
            .csrf { it.disable() }
            .apply {
                if (config.cors.enabled) {
                    cors { it.configurationSource(corsConfigurationSource) }
                } else {
                    cors { it.disable() }
                }
            }.sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { authorize ->
                authorize
                    .requestMatchers(HttpMethod.OPTIONS, "/**")
                    .permitAll()
                    // Endpoint-level user enforcement is declaratively handled by @RequireWwsUser and WwsUserPrincipal
                    .anyRequest()
                    .permitAll()
            }.exceptionHandling { handling ->
                handling.authenticationEntryPoint { req, response, _ ->
                    response.status = HttpServletResponse.SC_UNAUTHORIZED
                    response.contentType = "application/json"
                    response.writer.write(
                        """{"type":"UNAUTHORIZED_USER","message":"End-user authentication is required","request":"${req.method} ${req.requestURI}","status":401,"error":"Unauthorized","details":[]}""",
                    )
                }
            }.addFilterBefore(authenticationFilter, AnonymousAuthenticationFilter::class.java)

        return http.build()
    }
}
