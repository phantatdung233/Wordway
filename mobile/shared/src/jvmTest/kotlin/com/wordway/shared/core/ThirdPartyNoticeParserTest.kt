package com.wordway.shared.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ThirdPartyNoticeParserTest {
    @Test
    fun parsesAndroidAndIosNoticeFilesIntoStructuredSectionsAndItems() {
        val androidFile = findRepoFile("mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt")
        val iosFile = findRepoFile("mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt")

        listOf(androidFile, iosFile).forEach { file ->
            val parsed = ThirdPartyNoticeParser.parse(file.readText(Charsets.UTF_8))
            assertFalse(parsed.title.isBlank(), "Expected title for ${file.name}")
            assertNotNull(parsed.intro, "Expected intro for ${file.name}")
            assertNotNull(parsed.disclaimer, "Expected AI disclaimer for ${file.name}")
            assertTrue(
                parsed.disclaimer!!.contains("Google LLC"),
                "Expected disclaimer text preserved for ${file.name}",
            )
            assertEquals(5, parsed.sections.size, "Expected 5 sections in ${file.path}")

            val aiSection = parsed.sections[0]
            assertTrue(
                aiSection.items.any { it.name.contains("Gemma 4") && it.badge == ThirdPartyLicenseBadge.APACHE_2 },
                "Expected Gemma 4 Apache 2.0 card in ${file.path}",
            )
            assertTrue(
                aiSection.items.any {
                    it.name.contains("Supertone/supertonic-3") &&
                        it.badge == ThirdPartyLicenseBadge.OPEN_RAIL_M
                },
                "Expected Supertone OpenRAIL-M card in ${file.path}",
            )

            val libSection = parsed.sections[1]
            assertTrue(
                libSection.items.any { it.name.contains("SQLDelight") && it.badge == ThirdPartyLicenseBadge.APACHE_2 },
                "Expected SQLDelight Apache 2.0 card in ${file.path}",
            )
            assertFalse(
                libSection.items.any { it.name.contains("ONNX Runtime", ignoreCase = true) },
                "Mobile THIRD_PARTY_NOTICE must not contain ONNX Runtime in ${file.path}",
            )
            val sdkSection = parsed.sections[2]
            if (file.path.contains("androidApp")) {
                assertTrue(
                    libSection.items.any {
                        it.name.contains("Google AI Edge LiteRT", ignoreCase = true) &&
                            !it.name.contains("LiteRT-LM", ignoreCase = true) &&
                            it.badge == ThirdPartyLicenseBadge.APACHE_2
                    },
                    "Expected Android Google AI Edge LiteRT Apache 2.0 card in ${file.path}",
                )
                assertTrue(
                    sdkSection.items.any { it.name.contains("GenAI Speech Recognition", ignoreCase = true) },
                    "Expected ML Kit GenAI Speech Recognition SDK card in ${file.path}",
                )
            } else {
                assertTrue(
                    libSection.items.any {
                        it.name.contains("LiteRT-LM") && it.badge == ThirdPartyLicenseBadge.APACHE_2
                    },
                    "Expected iOS LiteRT-LM Apache 2.0 card in ${file.path}",
                )
                assertFalse(
                    sdkSection.items.any { it.name.contains("genai-speech-recognition", ignoreCase = true) },
                    "iOS THIRD_PARTY_NOTICE must not leak Android ML Kit GenAI SDK",
                )
            }

            val fontSection = parsed.sections[3]
            assertEquals(2, fontSection.items.size, "Expected Nunito + Be Vietnam Pro in ${file.path}")
            assertTrue(fontSection.items.all { it.badge == ThirdPartyLicenseBadge.SIL_OFL })
            assertTrue(parsed.sections[4].urls.isNotEmpty(), "Expected summary license links in ${file.path}")
        }
    }

    @Test
    fun handlesEmptyOrMinimalTextWithoutCrashing() {
        val empty = ThirdPartyNoticeParser.parse("   ")
        assertTrue(empty.sections.isEmpty())
        assertEquals("Giấy phép mã nguồn mở & mô hình", empty.title)
    }

    private fun findRepoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
