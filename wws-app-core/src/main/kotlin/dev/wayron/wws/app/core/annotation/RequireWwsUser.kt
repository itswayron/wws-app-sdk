package dev.wayron.wws.app.core.annotation

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class RequireWwsUser(
    val roles: Array<String> = [],
    val permissions: Array<String> = [],
    val requireEmailVerified: Boolean = false,
    val requireMfa: Boolean = false,
)
