# WWS Application SDK (`wws-app-sdk`)

Official Kotlin 2.4 / Java 21 / Spring Boot 4.2 **server-side / BFF** SDK for applications consuming **Wayron Web Services (WWS)** through the WWS Gateway.

## Modules

- **`dev.wayron.wws:wws-app-core`**: Framework-agnostic Kotlin core — `wwsAppConfig { ... }` DSL (`WwsAppConfig`), `WwsEndpointResolver` (`<service>.<baseDomain>` + optional `ingressUri` with HTTP `Host` / gRPC `:authority` override), `WwsUserPrincipal` / `WwsUserContext` (ThreadLocal + Coroutines + gRPC), `WwsClient` / `WwsServiceClient` (Apache HttpClient 5 sync + `suspend` with retry/backoff & `Retry-After`), `JwksWwsUserVerifier` (RS256 local verification with `kid` rotation & cooldown), `WwsGrpcChannelFactory` / `WwsGrpcClientInterceptor`, and standardized `WwsApiErrorPayload` / `WwsException` hierarchy.
- **`dev.wayron.wws:wws-app-auth`**: Typed client for **WWS Auth** (`WwsAuthClient` + coroutine counterpart `WwsAuthAsyncClient` via `wwsAuth.co`) — `login()` returning sealed `LoginResult` (`Authenticated | MfaRequired`), registration, invite acceptance, token refresh, logout, password recovery, MFA setup/confirm/disable/verify, profile (`me`), active `sessions`, application `config`, and `admin.users` (automatically scoped to `.asApplication()`), plus typed domain exceptions (`WwsAccountLockedException`, `WwsInvalidCredentialsException`, `WwsPasswordPolicyException`, etc.).
- **`dev.wayron.wws:wws-app-spring-boot-starter`**: Zero-boilerplate Spring Boot `4.2.0` Auto-Configuration centered around your `WwsAppConfig` bean — hybrid Bearer + `HttpOnly` cookie `WwsAppAuthenticationFilter` with transparent session auto-refresh and cookie rotation, `WwsSessionCookieManager`, `@RequireWwsUser` interceptor, `WwsUserPrincipal` argument resolver, `WwsAppRequestContextFilter` (`X-Request-Id`, client IP & `User-Agent`), `WwsAppExceptionHandler`, and Spring Security integration.
- **`dev.wayron.wws:wws-app-test`**: Testing toolkit — in-memory RSA JWT factory (`WwsAppTestJwtFactory`), `FakeWwsHttpTransport`, `@WithMockWwsUser`, `withWwsUser(...)` MockMvc DSL, `WwsAppStandaloneMockMvc`, and `withTestWwsUser`.

## Quick Start

### 1. Publish Locally (Development)

```bash
./gradlew check publishToMavenLocal
```

### 2. Dependencies

```kotlin
dependencies {
    implementation("dev.wayron.wws:wws-app-spring-boot-starter:0.1.0-SNAPSHOT")
    testImplementation("dev.wayron.wws:wws-app-test:0.1.0-SNAPSHOT")
}
```

### 3. Code-First Configuration (`WwsSdkConfig.kt`)

Like `wws-service-sdk`, the primary configuration contract is a `WwsAppConfig` `@Bean` built with the `wwsAppConfig { ... }` DSL so you decide where every value comes from (your own `@ConfigurationProperties`, `@Value`, `.env`, Vault, or environment variables):

```kotlin
@Configuration
class WwsSdkConfig {
    @Bean
    fun wwsAppConfig(props: MyAppProperties): WwsAppConfig =
        wwsAppConfig {
            apiKey = props.wwsApiKey
            applicationId = props.wwsApplicationId // optional: enforces applicationId claim match
            tenantId = props.wwsTenantId           // optional: enforces tenantId claim match
            baseDomain = "wws.local"               // prod: "wayron.dev"
            ingressUri = props.wwsIngressUri       // optional: e.g. "http://gateway:9080" in Docker

            session {
                bearerHeaderEnabled = true
                cookies {
                    enabled = true
                    autoRefresh = true
                    accessCookieName = "app_access_token"
                    refreshCookieName = "app_refresh_token"
                    secure = props.isProduction
                }
            }
        }
}
```

If no `WwsAppConfig` bean is declared, the starter falls back to `WwsAppProperties` (`wws.app.*`) and `WWS_*` environment variables.

See [`examples/spring-app-demo/`](../examples/spring-app-demo/README.md) for a complete runnable reference application.
