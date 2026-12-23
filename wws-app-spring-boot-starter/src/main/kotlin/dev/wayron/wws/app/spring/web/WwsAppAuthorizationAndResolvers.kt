package dev.wayron.wws.app.spring.web

import dev.wayron.wws.app.core.annotation.RequireWwsUser
import dev.wayron.wws.app.core.context.WwsUserContext
import dev.wayron.wws.app.core.context.WwsUserPrincipal
import dev.wayron.wws.app.core.exception.WwsLocalAuthException
import dev.wayron.wws.app.spring.security.SpringSecurityBridge
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.MethodParameter
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.HandlerMethod
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import org.springframework.web.servlet.HandlerInterceptor
import kotlin.reflect.KParameter
import kotlin.reflect.jvm.kotlinFunction

class WwsAppAuthorizationInterceptor : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (handler !is HandlerMethod) {
            return true
        }

        val methodRequirement = handler.getMethodAnnotation(RequireWwsUser::class.java)
        val classRequirement = handler.beanType.getAnnotation(RequireWwsUser::class.java)
        val effectiveRequirement = methodRequirement ?: classRequirement

        if (effectiveRequirement != null) {
            val authError = request.getAttribute(WwsAppAuthenticationFilter.ATTR_WWS_USER_AUTH_ERROR) as? WwsLocalAuthException
            if (authError != null) {
                throw authError
            }
            syncPrincipalFromSecurityContextIfAbsent()
            WwsUserContext.enforceRequirement(effectiveRequirement)
        }

        return true
    }

    companion object {
        internal fun syncPrincipalFromSecurityContextIfAbsent() {
            if (WwsUserContext.get() == null) {
                val springPrincipal = SpringSecurityBridge.currentPrincipalOrNull()
                if (springPrincipal != null) {
                    WwsUserContext.set(springPrincipal)
                }
            }
        }
    }
}

class WwsUserPrincipalArgumentResolver : HandlerMethodArgumentResolver {
    override fun supportsParameter(parameter: MethodParameter): Boolean =
        WwsUserPrincipal::class.java.isAssignableFrom(parameter.parameterType)

    override fun resolveArgument(
        parameter: MethodParameter,
        mavContainer: ModelAndViewContainer?,
        webRequest: NativeWebRequest,
        binderFactory: WebDataBinderFactory?,
    ): Any? {
        val nullable = isNullableKotlinParameter(parameter)
        val servletRequest = webRequest.getNativeRequest(HttpServletRequest::class.java)
        val authError =
            servletRequest?.getAttribute(WwsAppAuthenticationFilter.ATTR_WWS_USER_AUTH_ERROR) as? WwsLocalAuthException
        if (authError != null && !nullable) {
            throw authError
        }

        WwsAppAuthorizationInterceptor.syncPrincipalFromSecurityContextIfAbsent()
        return if (nullable) {
            WwsUserContext.get()
        } else {
            WwsUserContext.getRequired()
        }
    }
}

private fun isNullableKotlinParameter(parameter: MethodParameter): Boolean {
    val kFunc = parameter.method?.kotlinFunction ?: return parameter.isOptional
    val valueParams = kFunc.parameters.filter { it.kind == KParameter.Kind.VALUE }
    val kParam = valueParams.getOrNull(parameter.parameterIndex) ?: return parameter.isOptional
    return kParam.type.isMarkedNullable
}
