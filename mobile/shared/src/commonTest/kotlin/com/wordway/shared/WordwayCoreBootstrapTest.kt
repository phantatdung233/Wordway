package com.wordway.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class WordwayCoreBootstrapTest {
    @Test
    fun defaultsToVietnameseNativeLanguageFiveTargetLanguagesAndOfflineProcessingMode() {
        val info = WordwayCoreBootstrap.defaultInfo()

        assertEquals("vi", info.nativeLanguage)
        assertEquals(listOf("en", "ja", "ko", "zh", "fr"), info.supportedTargetLanguages)
        assertEquals("OFFLINE", info.defaultProcessingMode)
    }

    @Test
    fun roundTripsCoreBootstrapInfoThroughKotlinxSerialization() {
        val original = WordwayCoreBootstrap.defaultInfo()

        val encoded = WordwayCoreBootstrap.encodeInfo(original)
        val decoded = WordwayCoreBootstrap.decodeInfo(encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun exposesBootstrapInfoAsStateFlow() {
        val state = WordwayCoreBootstrap.observeBootstrapInfo()

        assertEquals(WordwayCoreBootstrap.defaultInfo(), state.value)
    }
}
