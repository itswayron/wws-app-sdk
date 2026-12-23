package dev.wayron.wws.app.spring.security

import dev.wayron.wws.app.core.context.WwsUserPrincipal
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.util.ClassUtils

class WwsUserAuthenticationToken(
    private val principal: WwsUserPrincipal,
) : AbstractAuthenticationToken(buildAuthorities(principal)) {
    init {
        isAuthenticated = true
    }

    override fun getCredentials(): Any? = principal.rawAccessToken

    override fun getPrincipal(): WwsUserPrincipal = principal

    companion object {
        private fun buildAuthorities(principal: WwsUserPrincipal): List<GrantedAuthority> {
            val roleAuthorities =
                principal.roles.map { raw ->
                    val normalized = raw.trim().removePrefix("ROLE_").uppercase()
                    SimpleGrantedAuthority("ROLE_$normalized")
                }
            val permAuthorities = principal.permissions.map { SimpleGrantedAuthority(it.trim()) }
            return (roleAuthorities + permAuthorities).distinct()
        }
    }
}

internal object SpringSecurityBridge {
    private val securityPresent: Boolean =
        ClassUtils.isPresent(
            "org.springframework.security.core.context.SecurityContextHolder",
            SpringSecurityBridge::class.java.classLoader,
        )

    fun bindPrincipal(principal: WwsUserPrincipal) {
        if (!securityPresent) return
        HolderAccess.bind(principal)
    }

    fun currentPrincipalOrNull(): WwsUserPrincipal? {
        if (!securityPresent) return null
        return HolderAccess.currentPrincipalOrNull()
    }

    private object HolderAccess {
        fun bind(principal: WwsUserPrincipal) {
            val context = SecurityContextHolder.createEmptyContext()
            context.authentication = WwsUserAuthenticationToken(principal)
            SecurityContextHolder.setContext(context)
        }

        fun currentPrincipalOrNull(): WwsUserPrincipal? =
            SecurityContextHolder.getContext().authentication?.principal as? WwsUserPrincipal
    }
}
