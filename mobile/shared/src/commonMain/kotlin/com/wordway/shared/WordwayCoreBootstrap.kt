package com.wordway.shared

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CoreBootstrapInfo(
    val nativeLanguage: String,
    val supportedTargetLanguages: List<String>,
    val defaultProcessingMode: String,
)

object WordwayCoreBootstrap {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    private val defaultBootstrapInfo = CoreBootstrapInfo(
        nativeLanguage = "vi",
        supportedTargetLanguages = listOf("en", "ja", "ko", "zh", "fr"),
        defaultProcessingMode = "OFFLINE",
    )

    private val bootstrapState = MutableStateFlow(defaultBootstrapInfo)

    fun defaultInfo(): CoreBootstrapInfo = defaultBootstrapInfo

    fun encodeInfo(info: CoreBootstrapInfo): String = json.encodeToString(info)

    fun decodeInfo(payload: String): CoreBootstrapInfo = json.decodeFromString(payload)

    fun observeBootstrapInfo(): StateFlow<CoreBootstrapInfo> = bootstrapState.asStateFlow()
}
