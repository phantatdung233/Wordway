package com.wordway.shared.core

/** Categorized open-source or model license badge for settings notice cards. */
enum class ThirdPartyLicenseBadge {
    APACHE_2,
    MIT,
    OPEN_RAIL_M,
    SIL_OFL,
    PROPRIETARY,
    OTHER,
}

/** Single licensed library, model, font, or SDK parsed from `THIRD_PARTY_NOTICE.txt`. */
data class ThirdPartyNoticeItem(
    val name: String,
    val subtitle: String? = null,
    val copyright: String? = null,
    val licenseLabel: String? = null,
    val badge: ThirdPartyLicenseBadge = ThirdPartyLicenseBadge.OTHER,
    val urls: List<String> = emptyList(),
)

/** Numbered category section parsed from `THIRD_PARTY_NOTICE.txt`. */
data class ThirdPartyNoticeSection(
    val number: Int,
    val title: String,
    val summaryParagraphs: List<String> = emptyList(),
    val items: List<ThirdPartyNoticeItem> = emptyList(),
    val urls: List<String> = emptyList(),
)

/** Structured representation of `THIRD_PARTY_NOTICE.txt` for Android & iOS settings sheets. */
data class ParsedThirdPartyNotice(
    val title: String,
    val intro: String?,
    val disclaimer: String?,
    val sections: List<ThirdPartyNoticeSection>,
)

/** Parses Android and iOS `THIRD_PARTY_NOTICE.txt` files into structured sections and cards. */
object ThirdPartyNoticeParser {
    private val URL_REGEX = Regex("""https?://[^\s)>]+""")
    private val SECTION_HEADER_REGEX = Regex("""^(\d+)\.\s+(.+)$""")
    private val SECTION_BAR_REGEX = Regex("""^={10,}$""")

    fun parse(rawText: String): ParsedThirdPartyNotice {
        val normalized = rawText.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) {
            return ParsedThirdPartyNotice(
                title = "Giấy phép mã nguồn mở & mô hình",
                intro = null,
                disclaimer = null,
                sections = emptyList(),
            )
        }

        val lines = normalized.lines()
        val sectionStarts = findSectionStarts(lines)
        val headerEnd = sectionStarts.firstOrNull()?.first ?: lines.size
        val (title, intro, disclaimer) = parsePreamble(lines.subList(0, headerEnd))

        val sections =
            sectionStarts.mapIndexed { idx, (headerLineIdx, number, rawHeading, bodyStartIdx) ->
                val nextBoundary = sectionStarts.getOrNull(idx + 1)?.first ?: lines.size
                val bodyLines =
                    if (bodyStartIdx <= nextBoundary) {
                        lines.subList(bodyStartIdx, nextBoundary)
                    } else {
                        emptyList()
                    }
                parseSection(
                    number = number,
                    rawHeading = rawHeading,
                    bodyLines = bodyLines,
                )
            }

        return ParsedThirdPartyNotice(
            title = title,
            intro = intro,
            disclaimer = disclaimer,
            sections = sections,
        )
    }

    private fun findSectionStarts(lines: List<String>): List<SectionAnchor> {
        val anchors = mutableListOf<SectionAnchor>()
        var idx = 0
        while (idx + 2 < lines.size) {
            if (SECTION_BAR_REGEX.matches(lines[idx].trim()) && SECTION_BAR_REGEX.matches(lines[idx + 2].trim())) {
                val heading = lines[idx + 1].trim()
                val match = SECTION_HEADER_REGEX.matchEntire(heading)
                if (match != null) {
                    val number = match.groupValues[1].toIntOrNull() ?: (anchors.size + 1)
                    anchors +=
                        SectionAnchor(
                            first = idx,
                            number = number,
                            rawHeading = match.groupValues[2].trim(),
                            bodyStart = idx + 3,
                        )
                    idx += 3
                    continue
                }
            }
            idx += 1
        }
        return anchors
    }

    private fun parsePreamble(preambleLines: List<String>): Triple<String, String?, String?> {
        var title = "Wordway — Giấy phép mã nguồn mở & mô hình"
        var index = 0
        while (index < preambleLines.size && preambleLines[index].isBlank()) {
            index += 1
        }
        if (index < preambleLines.size) {
            title = preambleLines[index].trim()
            index += 1
            if (index < preambleLines.size && preambleLines[index].trim().all { it == '=' }) {
                index += 1
            }
        }

        val disclaimerIdx = preambleLines.indexOfFirst { it.trim() == "AI LEARNING DISCLAIMER" }
        val introLines =
            if (disclaimerIdx >= index) {
                preambleLines.subList(index, disclaimerIdx)
            } else {
                preambleLines.subList(index, preambleLines.size)
            }
        val intro = collapseParagraphs(introLines).firstOrNull()

        val disclaimer =
            if (disclaimerIdx >= 0) {
                var bodyStart = disclaimerIdx + 1
                if (bodyStart < preambleLines.size && preambleLines[bodyStart].trim().all { it == '-' }) {
                    bodyStart += 1
                }
                collapseParagraphs(preambleLines.subList(bodyStart, preambleLines.size))
                    .joinToString("\n\n")
                    .ifBlank { null }
            } else {
                null
            }
        return Triple(title, intro, disclaimer)
    }

    private fun parseSection(
        number: Int,
        rawHeading: String,
        bodyLines: List<String>,
    ): ThirdPartyNoticeSection {
        val localizedTitle = localizeSectionTitle(number = number, fallback = rawHeading)
        val items = mutableListOf<ThirdPartyNoticeItem>()
        val paragraphs = mutableListOf<String>()
        val sectionUrls = linkedSetOf<String>()

        val blocks = splitBlankSeparatedBlocks(bodyLines)
        var currentGroupLicense: String? = null
        val sectionDefaultLicense = extractLicenseHint(rawHeading)

        for (block in blocks) {
            val trimmedLines = block.map { it.trimEnd() }.filter { it.isNotBlank() }
            if (trimmedLines.isEmpty()) continue

            val firstLine = trimmedLines.first().trim()
            val hasBullets = trimmedLines.any { it.trimStart().startsWith("- ") }

            if (hasBullets) {
                var idx = 0
                val preambleGroupLines = mutableListOf<String>()
                while (idx < trimmedLines.size && !trimmedLines[idx].trimStart().startsWith("- ")) {
                    preambleGroupLines += trimmedLines[idx].trim()
                    idx += 1
                }
                if (preambleGroupLines.isNotEmpty()) {
                    val headerText = preambleGroupLines.joinToString(" ")
                    val detectedGroupLicense = extractLicenseHint(headerText)
                    if (detectedGroupLicense != null && headerText.endsWith(":")) {
                        currentGroupLicense = detectedGroupLicense
                    } else {
                        val cleaned = headerText.removeSuffix(":")
                        if (cleaned.isNotBlank() && !isUrlOnlyBlock(cleaned)) {
                            paragraphs += cleaned
                            extractUrls(cleaned).forEach { sectionUrls += it }
                        }
                        if (detectedGroupLicense != null) {
                            currentGroupLicense = detectedGroupLicense
                        }
                    }
                }

                val bulletLines = trimmedLines.subList(idx, trimmedLines.size)
                val bulletChunks = splitBulletChunks(bulletLines)
                val allUrlsOnly =
                    bulletChunks.all { chunk ->
                        chunk.size == 1 &&
                            URL_REGEX.matches(
                                chunk
                                    .first()
                                    .trimStart()
                                    .removePrefix("- ")
                                    .trim(),
                            )
                    }
                if (allUrlsOnly) {
                    bulletChunks.forEach { chunk ->
                        extractUrls(chunk.joinToString(" ")).forEach { sectionUrls += it }
                    }
                    continue
                }

                for (chunk in bulletChunks) {
                    parseBulletItem(chunk, currentGroupLicense ?: sectionDefaultLicense)?.let { items += it }
                }
                continue
            }

            if (firstLine.endsWith(":") && trimmedLines.size == 1) {
                val hint = extractLicenseHint(firstLine)
                if (hint != null) {
                    currentGroupLicense = hint
                } else {
                    paragraphs += firstLine.removeSuffix(":")
                }
                continue
            }

            if (isStandaloneComponentBlock(trimmedLines, sectionDefaultLicense)) {
                items += parseComponentBlock(trimmedLines, currentGroupLicense ?: sectionDefaultLicense)
            } else {
                val joined = trimmedLines.joinToString(" ") { it.trim() }
                extractUrls(joined).forEach { sectionUrls += it }
                val cleanParagraph =
                    joined
                        .replace("Full texts:", "")
                        .trim()
                if (cleanParagraph.isNotEmpty()) {
                    paragraphs += cleanParagraph
                }
            }
        }

        return ThirdPartyNoticeSection(
            number = number,
            title = localizedTitle,
            summaryParagraphs = paragraphs,
            items = items,
            urls = sectionUrls.toList(),
        )
    }

    private fun parseBulletItem(
        chunkLines: List<String>,
        fallbackLicense: String?,
    ): ThirdPartyNoticeItem? {
        if (chunkLines.isEmpty()) return null
        val firstRaw =
            chunkLines
                .first()
                .trim()
                .removePrefix("- ")
                .trim()
        val continuationTitle = mutableListOf<String>()
        var cursor = 1
        // Multi-line bullet headings (e.g. "- AndroidX Credentials (...\n  ...)" without field prefix)
        while (cursor < chunkLines.size) {
            val line = chunkLines[cursor].trim()
            val stopContinuation =
                isMetadataFieldLine(line) ||
                    line.startsWith("Subject to ", ignoreCase = true) ||
                    URL_REGEX.containsMatchIn(line)
            if (stopContinuation) {
                break
            }
            continuationTitle += line
            cursor += 1
        }
        val rawTitle = (listOf(firstRaw) + continuationTitle).joinToString(" ").trim()
        if (rawTitle.isEmpty()) return null

        val (name, parenSubtitle) = splitNameAndParen(rawTitle)
        var copyright: String? = null
        var licenseLabel: String? = fallbackLicense
        val notes = mutableListOf<String>()
        val urls = linkedSetOf<String>()
        extractUrls(rawTitle).forEach { urls += it }

        for (lineIdx in cursor until chunkLines.size) {
            val line = chunkLines[lineIdx].trim()
            extractUrls(line).forEach { urls += it }
            when {
                line.startsWith("Copyright ", ignoreCase = true) -> copyright = line
                line.startsWith("License:", ignoreCase = true) -> {
                    licenseLabel = line.substringAfter(":").trim()
                }
                line.startsWith("Licensed under ", ignoreCase = true) -> {
                    licenseLabel = extractLicenseHint(line) ?: line.removePrefix("Licensed under ").trimEnd('.')
                }
                line.startsWith("Source:", ignoreCase = true) -> Unit
                line.startsWith("Subject to ", ignoreCase = true) -> {
                    if (licenseLabel == null) {
                        licenseLabel = "Điều khoản SDK"
                    }
                    notes += line
                }
                !isBareUrlLine(line) -> notes += line
            }
        }

        val combinedSubtitle =
            listOfNotNull(parenSubtitle, notes.takeIf { it.isNotEmpty() }?.joinToString(" · "))
                .joinToString(" · ")
                .ifBlank { null }
        val resolvedLicense = licenseLabel ?: extractLicenseHint(rawTitle) ?: "Mã nguồn mở"

        return ThirdPartyNoticeItem(
            name = name,
            subtitle = combinedSubtitle,
            copyright = copyright,
            licenseLabel = conciseLicenseLabel(resolvedLicense),
            badge = classifyLicense(resolvedLicense),
            urls = urls.toList(),
        )
    }

    private fun parseComponentBlock(
        lines: List<String>,
        fallbackLicense: String?,
    ): ThirdPartyNoticeItem {
        val rawTitle = lines.first().trim()
        val (name, parenSubtitle) = splitNameAndParen(rawTitle)
        var copyright: String? = null
        var licenseLabel: String? = fallbackLicense
        val urls = linkedSetOf<String>()

        for (idx in 1 until lines.size) {
            val line = lines[idx].trim()
            extractUrls(line).forEach { urls += it }
            when {
                line.startsWith("Copyright ", ignoreCase = true) -> copyright = line
                line.startsWith("License:", ignoreCase = true) -> licenseLabel = line.substringAfter(":").trim()
                line.startsWith("Licensed under ", ignoreCase = true) -> {
                    licenseLabel = extractLicenseHint(line) ?: line.removePrefix("Licensed under ").trimEnd('.')
                }
                line.startsWith("Source:", ignoreCase = true) -> Unit
            }
        }

        val resolvedLicense = licenseLabel ?: "Mã nguồn mở"
        return ThirdPartyNoticeItem(
            name = name,
            subtitle = parenSubtitle,
            copyright = copyright,
            licenseLabel = conciseLicenseLabel(resolvedLicense),
            badge = classifyLicense(resolvedLicense),
            urls = urls.toList(),
        )
    }

    private fun isStandaloneComponentBlock(
        lines: List<String>,
        sectionDefaultLicense: String?,
    ): Boolean {
        if (lines.size < 2) return false
        val first = lines.first().trim()
        if (first.endsWith(".") || first.endsWith(":")) return false
        return lines.drop(1).any { line ->
            val trimmed = line.trim()
            trimmed.startsWith("Copyright ", ignoreCase = true) ||
                trimmed.startsWith("License:", ignoreCase = true) ||
                trimmed.startsWith("Source:", ignoreCase = true) ||
                trimmed.startsWith("Licensed under ", ignoreCase = true)
        } ||
            (sectionDefaultLicense != null && lines.any { it.contains("http") })
    }

    private fun splitBlankSeparatedBlocks(lines: List<String>): List<List<String>> {
        val blocks = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        for (line in lines) {
            if (line.isBlank()) {
                if (current.isNotEmpty()) {
                    blocks += current.toList()
                    current.clear()
                }
            } else {
                current += line
            }
        }
        if (current.isNotEmpty()) {
            blocks += current.toList()
        }
        return blocks
    }

    private fun splitBulletChunks(lines: List<String>): List<List<String>> {
        val chunks = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        for (line in lines) {
            if (line.trimStart().startsWith("- ")) {
                if (current.isNotEmpty()) {
                    chunks += current.toList()
                    current.clear()
                }
                current += line
            } else if (current.isNotEmpty()) {
                current += line
            }
        }
        if (current.isNotEmpty()) {
            chunks += current.toList()
        }
        return chunks
    }

    private fun collapseParagraphs(lines: List<String>): List<String> =
        splitBlankSeparatedBlocks(lines).mapNotNull { block ->
            val joined = block.joinToString(" ") { it.trim() }.trim()
            joined.takeIf { it.isNotEmpty() }
        }

    private fun splitNameAndParen(raw: String): Pair<String, String?> {
        val openIdx = raw.lastIndexOf('(')
        val closeIdx = raw.lastIndexOf(')')
        if (openIdx > 0 && closeIdx == raw.length - 1 && closeIdx > openIdx + 1) {
            val candidateName = raw.substring(0, openIdx).trim()
            val candidateParen = raw.substring(openIdx + 1, closeIdx).trim()
            if (candidateName.isNotEmpty() && !URL_REGEX.matches(candidateParen)) {
                return candidateName to candidateParen
            }
        }
        return raw to null
    }

    private fun isMetadataFieldLine(line: String): Boolean =
        line.startsWith("Copyright ", ignoreCase = true) ||
            line.startsWith("License:", ignoreCase = true) ||
            line.startsWith("Source:", ignoreCase = true) ||
            line.startsWith("Licensed under ", ignoreCase = true)

    private fun isBareUrlLine(line: String): Boolean {
        val stripped = line.trim().trim('(', ')')
        return URL_REGEX.matches(stripped)
    }

    private fun isUrlOnlyBlock(text: String): Boolean = text.trim() == "Full texts:" || text.trim() == "Full text:"

    private fun extractUrls(text: String): List<String> =
        URL_REGEX
            .findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ';') }
            .toList()

    private fun extractLicenseHint(text: String): String? {
        val lower = text.lowercase()
        return when {
            "apache license" in lower || "apache 2.0" in lower -> "Apache 2.0"
            "openrail" in lower || "open rail-m" in lower -> "OpenRAIL-M"
            "sil open font" in lower -> "SIL OFL 1.1"
            "mit license" in lower -> "MIT"
            "terms of service" in lower || "platform" in lower -> "Điều khoản SDK"
            else -> null
        }
    }

    private fun conciseLicenseLabel(raw: String): String {
        val lower = raw.lowercase()
        return when {
            "apache" in lower -> "Apache 2.0"
            "openrail" in lower || "open rail-m" in lower -> "OpenRAIL-M"
            "sil open font" in lower || "ofl" in lower -> "SIL OFL 1.1"
            "mit" in lower -> "MIT"
            "điều khoản" in lower || "terms" in lower -> "Điều khoản SDK"
            else -> raw
        }
    }

    private fun classifyLicense(raw: String): ThirdPartyLicenseBadge {
        val lower = raw.lowercase()
        return when {
            "apache" in lower -> ThirdPartyLicenseBadge.APACHE_2
            "mit" in lower -> ThirdPartyLicenseBadge.MIT
            "openrail" in lower || "open rail" in lower -> ThirdPartyLicenseBadge.OPEN_RAIL_M
            "sil" in lower || "ofl" in lower -> ThirdPartyLicenseBadge.SIL_OFL
            "terms" in lower || "điều khoản" in lower -> ThirdPartyLicenseBadge.PROPRIETARY
            else -> ThirdPartyLicenseBadge.OTHER
        }
    }

    private fun localizeSectionTitle(
        number: Int,
        fallback: String,
    ): String =
        when (number) {
            1 -> "Mô hình AI & Giọng nói"
            2 -> "Thư viện mã nguồn mở"
            3 -> "SDK nền tảng & Tuân thủ"
            4 -> "Phông chữ (SIL OFL 1.1)"
            5 -> "Tóm tắt giấy phép"
            else -> fallback
        }

    private data class SectionAnchor(
        val first: Int,
        val number: Int,
        val rawHeading: String,
        val bodyStart: Int,
    )
}
