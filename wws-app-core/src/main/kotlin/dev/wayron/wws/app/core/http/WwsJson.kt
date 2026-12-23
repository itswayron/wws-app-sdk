package dev.wayron.wws.app.core.http

import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

object WwsJson {
    val defaultMapper: ObjectMapper by lazy {
        createObjectMapper()
    }

    fun createObjectMapper(): ObjectMapper =
        JsonMapper
            .builder()
            .addModule(KotlinModule.Builder().build())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()
}
