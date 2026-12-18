import AVFoundation
import CoreML
import Foundation
import os
#if canImport(UIKit)
import UIKit
#endif
#if canImport(WordwayShared)
import WordwayShared
#endif

private let coreMlTtsLogger = Logger(subsystem: "com.wordway.app", category: "CoreMlSupertonic3Tts")

/// Explicit error types raised by the iOS CoreML FP16 Supertonic 3 TTS pipeline and
/// propagated back to KMP `CompositeNeuralTextToSpeechPort` (never silently swallowed).
enum Supertonic3Error: Error, Equatable, LocalizedError, Sendable {
    case unsupportedLanguage(String)
    case missingAsset(String)
    case invalidAssetFormat(String)
    case emptyEncodedTokens(String)
    case invalidDuration(Float)
    case predictionFailed(model: String, detail: String)
    case invalidTensorShape(tensor: String, actual: [Int], expected: [Int])
    case unsupportedTensorType(tensor: String, rawType: Int)
    case emptyWaveform
    case audioEngineFailure(String)

    var errorDescription: String? {
        switch self {
        case .unsupportedLanguage(let lang):
            return "Supertonic 3 chưa hỗ trợ mã ngôn ngữ '\(lang)' — chuyển sang giọng hệ thống."
        case .missingAsset(let rel):
            return "Thiếu tệp Supertonic 3 bắt buộc: \(rel)"
        case .invalidAssetFormat(let detail):
            return "Định dạng tài nguyên Supertonic 3 không hợp lệ: \(detail)"
        case .emptyEncodedTokens(let lang):
            return "Supertonic 3 không có ký tự hợp lệ cho ngôn ngữ '\(lang)' — chuyển sang giọng hệ thống."
        case .invalidDuration(let duration):
            return "Supertonic 3 duration_predictor trả về độ dài không hợp lệ (\(duration))."
        case .predictionFailed(let model, let detail):
            return "Supertonic 3 CoreML lỗi tại \(model): \(detail)"
        case .invalidTensorShape(let tensor, let actual, let expected):
            return "Supertonic 3 sai kích thước tensor \(tensor): \(actual) != \(expected)"
        case .unsupportedTensorType(let tensor, let rawType):
            return "Supertonic 3 kiểu dữ liệu tensor không hỗ trợ cho \(tensor) (\(rawType))."
        case .emptyWaveform:
            return "Supertonic 3 vocoder không tạo ra mẫu âm thanh."
        case .audioEngineFailure(let detail):
            return "AVAudioEngine không thể phát âm thanh CoreML TTS: \(detail)"
        }
    }
}

/// Decodes `tts.json` runtime parameters (`sample_rate`, `base_chunk_size`,
/// `chunk_compress_factor`, `latent_dim`).
struct Supertonic3Config: Equatable, Sendable {
    static let defaultSampleRate = 44_100
    static let defaultBaseChunkSize = 512
    static let defaultChunkCompressFactor = 6
    static let defaultLatentDim = 24

    let sampleRate: Int
    let baseChunkSize: Int
    let chunkCompressFactor: Int
    let latentDim: Int

    init(
        sampleRate: Int = defaultSampleRate,
        baseChunkSize: Int = defaultBaseChunkSize,
        chunkCompressFactor: Int = defaultChunkCompressFactor,
        latentDim: Int = defaultLatentDim
    ) {
        self.sampleRate = sampleRate
        self.baseChunkSize = baseChunkSize
        self.chunkCompressFactor = chunkCompressFactor
        self.latentDim = latentDim
    }

    var chunkSize: Int {
        baseChunkSize * chunkCompressFactor
    }

    var effectiveLatentDim: Int {
        latentDim * chunkCompressFactor
    }

    static func parseJson(_ data: Data) throws -> Supertonic3Config {
        let obj: Any
        do {
            obj = try JSONSerialization.jsonObject(with: data, options: [])
        } catch {
            throw Supertonic3Error.invalidAssetFormat("tts.json: \(error.localizedDescription)")
        }
        guard let root = obj as? [String: Any] else {
            throw Supertonic3Error.invalidAssetFormat("tts.json phải là JSON object.")
        }
        let ae = root["ae"] as? [String: Any]
        let ttl = root["ttl"] as? [String: Any]
        let sampleRate = (ae?["sample_rate"] as? NSNumber)?.intValue ?? defaultSampleRate
        let baseChunk = (ae?["base_chunk_size"] as? NSNumber)?.intValue ?? defaultBaseChunkSize
        let compressFactor = (ttl?["chunk_compress_factor"] as? NSNumber)?.intValue ?? defaultChunkCompressFactor
        let latentDim = (ttl?["latent_dim"] as? NSNumber)?.intValue ?? defaultLatentDim
        guard sampleRate >= 8_000, sampleRate <= 48_000, baseChunk > 0, compressFactor > 0, latentDim > 0 else {
            throw Supertonic3Error.invalidAssetFormat("Thông số tts.json vượt phạm vi hợp lệ.")
        }
        return Supertonic3Config(
            sampleRate: sampleRate,
            baseChunkSize: baseChunk,
            chunkCompressFactor: compressFactor,
            latentDim: latentDim
        )
    }
}

/// Decodes `voice_styles/F1.json` / `voice_styles/M1.json` embeddings (`style_ttl`, `style_dp`).
struct Supertonic3VoiceStyle: Equatable, Sendable {
    struct TensorData: Equatable, Sendable {
        let shape: [Int]
        let values: [Float]
    }

    let ttl: TensorData
    let dp: TensorData

    static func parseJson(_ data: Data) throws -> Supertonic3VoiceStyle {
        let obj: Any
        do {
            obj = try JSONSerialization.jsonObject(with: data, options: [])
        } catch {
            throw Supertonic3Error.invalidAssetFormat("voice_style: \(error.localizedDescription)")
        }
        guard let root = obj as? [String: Any] else {
            throw Supertonic3Error.invalidAssetFormat("voice_style phải là JSON object.")
        }
        guard let ttlObj = root["style_ttl"] as? [String: Any] else {
            throw Supertonic3Error.invalidAssetFormat("voice_style thiếu style_ttl.")
        }
        guard let dpObj = root["style_dp"] as? [String: Any] else {
            throw Supertonic3Error.invalidAssetFormat("voice_style thiếu style_dp.")
        }
        return Supertonic3VoiceStyle(
            ttl: try parseStyleComponent(ttlObj, fieldName: "style_ttl"),
            dp: try parseStyleComponent(dpObj, fieldName: "style_dp")
        )
    }

    private static func parseStyleComponent(
        _ component: [String: Any],
        fieldName: String
    ) throws -> TensorData {
        guard let dimsNumbers = component["dims"] as? [NSNumber], !dimsNumbers.isEmpty else {
            throw Supertonic3Error.invalidAssetFormat("Supertonic 3 \(fieldName) thiếu dims.")
        }
        let shape = dimsNumbers.map { $0.intValue }
        var expectedCount = 1
        for dim in shape {
            guard dim > 0 else {
                throw Supertonic3Error.invalidAssetFormat("Supertonic 3 \(fieldName) có chiều không hợp lệ: \(dim)")
            }
            let (next, overflow) = expectedCount.multipliedReportingOverflow(by: dim)
            guard !overflow else {
                throw Supertonic3Error.invalidAssetFormat("Supertonic 3 \(fieldName) tràn kích thước.")
            }
            expectedCount = next
        }
        guard let dataNode = component["data"] else {
            throw Supertonic3Error.invalidAssetFormat("Supertonic 3 \(fieldName) thiếu data.")
        }
        var flat: [Float] = []
        flat.reserveCapacity(expectedCount)
        try flattenFloatJson(dataNode, into: &flat, fieldName: fieldName)
        guard flat.count == expectedCount else {
            throw Supertonic3Error.invalidAssetFormat(
                "Supertonic 3 \(fieldName) số phần tử \(flat.count) != \(expectedCount)."
            )
        }
        return TensorData(shape: shape, values: flat)
    }

    private static func flattenFloatJson(
        _ node: Any,
        into out: inout [Float],
        fieldName: String
    ) throws {
        if let arr = node as? [Any] {
            for child in arr {
                try flattenFloatJson(child, into: &out, fieldName: fieldName)
            }
        } else if let number = node as? NSNumber {
            out.append(number.floatValue)
        } else {
            throw Supertonic3Error.invalidAssetFormat("Supertonic 3 \(fieldName) chứa phần tử không phải số.")
        }
    }
}

/// NFKD normalization, punctuation/expression cleanup, safe bucket-160 chunking,
/// and `unicode_indexer.json` token encoding for CoreML Supertonic 3 (ADR-0016).
enum Supertonic3TextProcessor {
    static let coreMlBucketSize = 160
    static let latinChunkMaxChars = 140
    static let cjkChunkMaxChars = 80
    static let shortTermMaxChars = 25
    static let shortTermDiffusionSteps = 4
    static let defaultSentenceDiffusionSteps = 3

    static let availableLangs: Set<String> = [
        "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et",
        "fi", "fr", "hi", "hr", "hu", "id", "it", "lt", "lv", "nl", "pl",
        "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
    ]

    struct EncodedBucketText: Equatable, Sendable {
        let textIds: [Int32]
        let textMask: [Float]
        let validTokenCount: Int
        let mappedContentTokens: Int
    }

    private static let symbolReplacements: [(String, String)] = [
        ("\u{2013}", "-"),
        ("\u{2011}", "-"),
        ("\u{2014}", "-"),
        ("_", " "),
        ("\u{201C}", "\""),
        ("\u{201D}", "\""),
        ("\u{2018}", "'"),
        ("\u{2019}", "'"),
        ("\u{00B4}", "'"),
        ("`", "'"),
        ("[", " "),
        ("]", " "),
        ("|", " "),
        ("/", " "),
        ("#", " "),
        ("\u{2192}", " "),
        ("\u{2190}", " "),
    ]

    private static let expressionReplacements: [(String, String)] = [
        ("@", " at "),
        ("e.g.,", "for example, "),
        ("i.e.,", "that is, "),
    ]

    private static let punctSpacingReplacements: [(String, String)] = [
        (" ,", ","),
        (" .", "."),
        (" !", "!"),
        (" ?", "?"),
        (" ;", ";"),
        (" :", ":"),
        (" '", "'"),
    ]

    private static let terminalPunctuationSet = CharacterSet(
        charactersIn: ".!?;:,'\"\u{201C}\u{201D}\u{2018}\u{2019})]}…。」』】〉》›»"
    )
    private static let cjkJoinNoSpaceChars: Set<Character> = ["。", "！", "？", "、", "，"]
    private static let specialSymbolSet = CharacterSet(charactersIn: "♥☆♡©\\")

    private static let paragraphSplitRegex = try! NSRegularExpression(pattern: "\\n\\s*\\n+", options: [])
    private static let sentenceSplitRegex = try! NSRegularExpression(
        pattern:
            "(?<!Mr\\.)(?<!Mrs\\.)(?<!Ms\\.)(?<!Dr\\.)(?<!Prof\\.)(?<!Sr\\.)(?<!Jr\\.)"
            + "(?<!Ph\\.D\\.)(?<!etc\\.)(?<!e\\.g\\.)(?<!i\\.e\\.)(?<!vs\\.)(?<!Inc\\.)"
            + "(?<!Ltd\\.)(?<!Co\\.)(?<!Corp\\.)(?<!St\\.)(?<!Ave\\.)(?<!Blvd\\.)"
            + "(?<!\\b[A-Z]\\.)(?:(?<=[.!?])\\s+|(?<=[。！？])\\s*)",
        options: []
    )
    private static let clauseSplitRegex = try! NSRegularExpression(pattern: "(?<=[,、，])\\s*", options: [])
    private static let multiWhitespaceRegex = try! NSRegularExpression(pattern: "\\s+", options: [])

    static func parseUnicodeIndexer(_ data: Data) throws -> [Int32] {
        let obj: Any
        do {
            obj = try JSONSerialization.jsonObject(with: data, options: [])
        } catch {
            throw Supertonic3Error.invalidAssetFormat("unicode_indexer.json: \(error.localizedDescription)")
        }
        guard let arr = obj as? [NSNumber] else {
            throw Supertonic3Error.invalidAssetFormat("unicode_indexer.json phải là mảng số nguyên.")
        }
        return arr.map { $0.int32Value }
    }

    static func resolveDiffusionSteps(
        for chunk: String,
        overrideSteps: Int? = nil
    ) -> Int {
        if let overrideSteps, overrideSteps >= 1 {
            return overrideSteps
        }
        let trimmed = chunk.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.count <= shortTermMaxChars
            ? shortTermDiffusionSteps
            : defaultSentenceDiffusionSteps
    }

    static func preprocessText(
        _ rawText: String,
        langTag: String
    ) throws -> String {
        let normalizedLang = langTag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard availableLangs.contains(normalizedLang) else {
            throw Supertonic3Error.unsupportedLanguage(langTag)
        }
        var text = rawText.decomposedStringWithCompatibilityMapping
        text = stripEmojis(text)

        for (old, replacement) in symbolReplacements {
            text = text.replacingOccurrences(of: old, with: replacement)
        }
        text = String(text.unicodeScalars.filter { !specialSymbolSet.contains($0) })
        for (old, replacement) in expressionReplacements {
            text = text.replacingOccurrences(of: old, with: replacement)
        }
        for (old, replacement) in punctSpacingReplacements {
            text = text.replacingOccurrences(of: old, with: replacement)
        }
        while text.contains("\"\"") {
            text = text.replacingOccurrences(of: "\"\"", with: "\"")
        }
        while text.contains("''") {
            text = text.replacingOccurrences(of: "''", with: "'")
        }
        while text.contains("``") {
            text = text.replacingOccurrences(of: "``", with: "`")
        }

        let nsRange = NSRange(text.startIndex..<text.endIndex, in: text)
        text = multiWhitespaceRegex
            .stringByReplacingMatches(in: text, options: [], range: nsRange, withTemplate: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)

        if let lastScalar = text.unicodeScalars.last, !terminalPunctuationSet.contains(lastScalar) {
            text += "."
        }
        return "<\(normalizedLang)>\(text)</\(normalizedLang)>"
    }

    static func chunkText(
        _ rawText: String,
        langTag: String
    ) -> [String] {
        let normalizedLang = langTag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let maxLen = (normalizedLang == "ko" || normalizedLang == "ja")
            ? cjkChunkMaxChars
            : latinChunkMaxChars
        let trimmed = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return [] }

        let paragraphs = splitRegex(paragraphSplitRegex, in: trimmed)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        var chunks: [String] = []
        for paragraph in paragraphs {
            if paragraph.count <= maxLen {
                chunks.append(paragraph)
                continue
            }
            let sentences = splitRegex(sentenceSplitRegex, in: paragraph)
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            var current = ""
            for sentence in sentences {
                let sep: String
                if normalizedLang == "ja", let last = current.last, cjkJoinNoSpaceChars.contains(last) {
                    sep = ""
                } else {
                    sep = " "
                }
                if sentence.count > maxLen {
                    if !current.isEmpty {
                        chunks.append(current.trimmingCharacters(in: .whitespacesAndNewlines))
                        current = ""
                    }
                    splitOversizedSentence(sentence, maxLen: maxLen, langTag: normalizedLang, out: &chunks)
                } else if current.isEmpty {
                    current = sentence
                } else if current.count + sep.count + sentence.count <= maxLen {
                    current = "\(current)\(sep)\(sentence)"
                } else {
                    chunks.append(current.trimmingCharacters(in: .whitespacesAndNewlines))
                    current = sentence
                }
            }
            if !current.isEmpty {
                chunks.append(current.trimmingCharacters(in: .whitespacesAndNewlines))
            }
        }
        return chunks
    }

    static func splitChunksToFitBucket(
        rawText: String,
        langTag: String,
        indexer: [Int32],
        maxTokens: Int = coreMlBucketSize
    ) throws -> [String] {
        let initialChunks = chunkText(rawText, langTag: langTag)
        var fitted: [String] = []
        fitted.reserveCapacity(initialChunks.count)
        for chunk in initialChunks {
            let rawTokens = try encodeRawTokens(rawChunk: chunk, langTag: langTag, indexer: indexer)
            if rawTokens.tokenIds.count <= maxTokens {
                fitted.append(chunk)
                continue
            }
            try splitChunkByTokenBudget(
                chunk,
                langTag: langTag,
                indexer: indexer,
                maxTokens: maxTokens,
                out: &fitted
            )
        }
        return fitted
    }

    static func encodeTextToBucket(
        rawChunk: String,
        langTag: String,
        indexer: [Int32],
        bucketSize: Int = coreMlBucketSize
    ) throws -> EncodedBucketText {
        let encoded = try encodeRawTokens(rawChunk: rawChunk, langTag: langTag, indexer: indexer)
        let validCount = min(bucketSize, encoded.tokenIds.count)
        var paddedIds = [Int32](repeating: 0, count: bucketSize)
        var mask = [Float](repeating: 0, count: bucketSize)
        for idx in 0..<validCount {
            paddedIds[idx] = encoded.tokenIds[idx]
            mask[idx] = 1.0
        }
        return EncodedBucketText(
            textIds: paddedIds,
            textMask: mask,
            validTokenCount: validCount,
            mappedContentTokens: encoded.mappedContentTokens
        )
    }

    private static func encodeRawTokens(
        rawChunk: String,
        langTag: String,
        indexer: [Int32]
    ) throws -> (tokenIds: [Int32], mappedContentTokens: Int) {
        let normalizedLang = langTag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let wrapped = try preprocessText(rawChunk, langTag: normalizedLang)
        let openTagCount = "<\(normalizedLang)>".unicodeScalars.count
        let closeTagCount = "</\(normalizedLang)>".unicodeScalars.count
        let scalars = Array(wrapped.unicodeScalars)
        let innerStart = openTagCount
        let innerEnd = max(innerStart, scalars.count - closeTagCount)

        var tokenIds: [Int32] = []
        tokenIds.reserveCapacity(scalars.count)
        var mappedContentTokens = 0

        for (idx, scalar) in scalars.enumerated() {
            let codePoint = Int(scalar.value)
            let mapped = (codePoint >= 0 && codePoint < indexer.count) ? indexer[codePoint] : -1
            if mapped >= 0 {
                tokenIds.append(mapped)
                if idx >= innerStart && idx < innerEnd &&
                    !CharacterSet.whitespacesAndNewlines.contains(scalar) &&
                    scalar != "." {
                    mappedContentTokens += 1
                }
            }
        }
        return (tokenIds, mappedContentTokens)
    }

    private static func splitChunkByTokenBudget(
        _ chunk: String,
        langTag: String,
        indexer: [Int32],
        maxTokens: Int,
        out: inout [String]
    ) throws {
        let words = chunk.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        if words.count <= 1 {
            try splitSingleTokenByCharacters(
                chunk,
                langTag: langTag,
                indexer: indexer,
                maxTokens: maxTokens,
                out: &out
            )
            return
        }

        var current = ""
        for word in words {
            let candidate = current.isEmpty ? word : "\(current) \(word)"
            let count = try encodeRawTokens(rawChunk: candidate, langTag: langTag, indexer: indexer).tokenIds.count
            if count <= maxTokens {
                current = candidate
            } else {
                if !current.isEmpty {
                    out.append(current)
                    current = ""
                }
                let singleCount = try encodeRawTokens(rawChunk: word, langTag: langTag, indexer: indexer).tokenIds.count
                if singleCount <= maxTokens {
                    current = word
                } else {
                    try splitSingleTokenByCharacters(
                        word,
                        langTag: langTag,
                        indexer: indexer,
                        maxTokens: maxTokens,
                        out: &out
                    )
                }
            }
        }
        if !current.isEmpty {
            out.append(current)
        }
    }

    private static func splitSingleTokenByCharacters(
        _ token: String,
        langTag: String,
        indexer: [Int32],
        maxTokens: Int,
        out: inout [String]
    ) throws {
        var current = ""
        for ch in token {
            let candidate = current + String(ch)
            let count = try encodeRawTokens(rawChunk: candidate, langTag: langTag, indexer: indexer).tokenIds.count
            if count <= maxTokens || current.isEmpty {
                current = candidate
            } else {
                out.append(current)
                current = String(ch)
            }
        }
        if !current.isEmpty {
            out.append(current)
        }
    }

    private static func splitOversizedSentence(
        _ sentence: String,
        maxLen: Int,
        langTag: String,
        out: inout [String]
    ) {
        let clauseParts = splitRegex(clauseSplitRegex, in: sentence)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        var current = ""
        for part in clauseParts {
            let sep: String
            if langTag == "ja", let last = current.last, cjkJoinNoSpaceChars.contains(last) {
                sep = ""
            } else {
                sep = " "
            }
            if part.count > maxLen {
                if !current.isEmpty {
                    out.append(current.trimmingCharacters(in: .whitespacesAndNewlines))
                    current = ""
                }
                let words = splitRegex(multiWhitespaceRegex, in: part).filter { !$0.isEmpty }
                var wordChunk = ""
                for word in words {
                    if word.count > maxLen {
                        if !wordChunk.isEmpty {
                            out.append(wordChunk.trimmingCharacters(in: .whitespacesAndNewlines))
                            wordChunk = ""
                        }
                        var start = word.startIndex
                        while start < word.endIndex {
                            let end = word.index(start, offsetBy: maxLen, limitedBy: word.endIndex) ?? word.endIndex
                            out.append(String(word[start..<end]))
                            start = end
                        }
                    } else if !wordChunk.isEmpty && wordChunk.count + 1 + word.count > maxLen {
                        out.append(wordChunk.trimmingCharacters(in: .whitespacesAndNewlines))
                        wordChunk = word
                    } else {
                        wordChunk = wordChunk.isEmpty ? word : "\(wordChunk) \(word)"
                    }
                }
                if !wordChunk.isEmpty {
                    out.append(wordChunk.trimmingCharacters(in: .whitespacesAndNewlines))
                }
            } else if current.isEmpty {
                current = part
            } else if current.count + sep.count + part.count <= maxLen {
                current = "\(current)\(sep)\(part)"
            } else {
                out.append(current.trimmingCharacters(in: .whitespacesAndNewlines))
                current = part
            }
        }
        if !current.isEmpty {
            out.append(current.trimmingCharacters(in: .whitespacesAndNewlines))
        }
    }

    private static func splitRegex(_ regex: NSRegularExpression, in text: String) -> [String] {
        let fullRange = NSRange(text.startIndex..<text.endIndex, in: text)
        let matches = regex.matches(in: text, options: [], range: fullRange)
        if matches.isEmpty {
            return [text]
        }
        var parts: [String] = []
        var currentStart = text.startIndex
        for match in matches {
            guard let swiftRange = Range(match.range, in: text) else { continue }
            parts.append(String(text[currentStart..<swiftRange.lowerBound]))
            currentStart = swiftRange.upperBound
        }
        parts.append(String(text[currentStart..<text.endIndex]))
        return parts
    }

    private static func stripEmojis(_ text: String) -> String {
        var scalars = String.UnicodeScalarView()
        scalars.reserveCapacity(text.unicodeScalars.count)
        for scalar in text.unicodeScalars where !isEmojiCodePoint(scalar.value) {
            scalars.append(scalar)
        }
        return String(scalars)
    }

    private static func isEmojiCodePoint(_ cp: UInt32) -> Bool {
        (0x1F600...0x1F64F).contains(cp)
            || (0x1F300...0x1F5FF).contains(cp)
            || (0x1F680...0x1F6FF).contains(cp)
            || (0x1F700...0x1F77F).contains(cp)
            || (0x1F780...0x1F7FF).contains(cp)
            || (0x1F800...0x1F8FF).contains(cp)
            || (0x1F900...0x1F9FF).contains(cp)
            || (0x1FA00...0x1FA6F).contains(cp)
            || (0x1FA70...0x1FAFF).contains(cp)
            || (0x2600...0x26FF).contains(cp)
            || (0x2700...0x27BF).contains(cp)
            || (0x1F1E6...0x1F1FF).contains(cp)
    }

    static func containsSpeakableContent(_ chunk: String) -> Bool {
        chunk.unicodeScalars.contains { scalar in
            scalar.properties.isAlphabetic || scalar.properties.numericType != nil
        }
    }
}

/// CoreML `MLMultiArray` stride-safe reader/writer supporting `.float16`, `.float32`, `.double`,
/// and `.int32` across padded Apple Neural Engine row strides.
enum CoreMlMultiArraySupport {
    @inline(__always)
    static func decodeFloat16(bitPattern raw: UInt16) -> Float {
        #if arch(arm64)
        return Float(Float16(bitPattern: raw))
        #else
        return decodeFloat16Portable(bitPattern: raw)
        #endif
    }

    static func decodeFloat16Portable(bitPattern raw: UInt16) -> Float {
        let sign = UInt32(raw & 0x8000) << 16
        let exponent = UInt32((raw >> 10) & 0x1F)
        let mantissa = UInt32(raw & 0x03FF)
        if exponent == 0 {
            if mantissa == 0 {
                return Float(bitPattern: sign)
            }
            var m = mantissa
            var exp32: UInt32 = 127 - 15 + 1
            while (m & 0x0400) == 0 {
                m <<= 1
                exp32 -= 1
            }
            m &= 0x03FF
            return Float(bitPattern: sign | (exp32 << 23) | (m << 13))
        }
        if exponent == 0x1F {
            return Float(bitPattern: sign | 0x7F80_0000 | (mantissa << 13))
        }
        let exp32 = exponent + (127 - 15)
        return Float(bitPattern: sign | (exp32 << 23) | (mantissa << 13))
    }

    static func makeInt32Array(
        shape: [Int],
        values: [Int32],
        tensorName: String
    ) throws -> MLMultiArray {
        let expectedCount = shape.reduce(1, *)
        guard values.count == expectedCount else {
            throw Supertonic3Error.invalidTensorShape(
                tensor: tensorName,
                actual: [values.count],
                expected: shape
            )
        }
        let nsShape = shape.map { NSNumber(value: $0) }
        let array = try MLMultiArray(shape: nsShape, dataType: .int32)
        array.withUnsafeMutableBytes { ptr, strides in
            let dst = ptr.bindMemory(to: Int32.self)
            writeStridedElements(
                shape: shape,
                strides: strides,
                source: values,
                destination: dst
            )
        }
        return array
    }

    static func makeFloat32Array(
        shape: [Int],
        values: [Float],
        tensorName: String
    ) throws -> MLMultiArray {
        let expectedCount = shape.reduce(1, *)
        guard values.count == expectedCount else {
            throw Supertonic3Error.invalidTensorShape(
                tensor: tensorName,
                actual: [values.count],
                expected: shape
            )
        }
        let nsShape = shape.map { NSNumber(value: $0) }
        let array = try MLMultiArray(shape: nsShape, dataType: .float32)
        array.withUnsafeMutableBytes { ptr, strides in
            let dst = ptr.bindMemory(to: Float32.self)
            writeStridedElements(
                shape: shape,
                strides: strides,
                source: values,
                destination: dst
            )
        }
        return array
    }

    static func readFloatArray(
        _ multiArray: MLMultiArray,
        tensorName: String,
        expectedShape: [Int]? = nil,
        maxLastDimCount: Int? = nil
    ) throws -> [Float] {
        let actualShape = multiArray.shape.map { $0.intValue }
        if let expectedShape, actualShape != expectedShape {
            throw Supertonic3Error.invalidTensorShape(
                tensor: tensorName,
                actual: actualShape,
                expected: expectedShape
            )
        }
        let strides = multiArray.strides.map { $0.intValue }
        guard !actualShape.isEmpty, strides.count == actualShape.count else {
            throw Supertonic3Error.invalidTensorShape(
                tensor: tensorName,
                actual: actualShape,
                expected: expectedShape ?? []
            )
        }

        let dims = actualShape
        let lastDimIndex = dims.count - 1
        let effectiveLastDim = maxLastDimCount.map { max(0, min(dims[lastDimIndex], $0)) } ?? dims[lastDimIndex]
        if effectiveLastDim == 0 {
            return []
        }

        var effectiveDims = dims
        effectiveDims[lastDimIndex] = effectiveLastDim
        let outCount = effectiveDims.reduce(1, *)
        var out = [Float](repeating: 0, count: outCount)

        let dataType = multiArray.dataType
        switch dataType {
        case .float16:
            multiArray.withUnsafeBytes { ptr in
                let src = ptr.bindMemory(to: UInt16.self)
                readStridedElements(
                    dims: effectiveDims,
                    strides: strides,
                    output: &out
                ) { offset in
                    decodeFloat16(bitPattern: src[offset])
                }
            }
        case .float32:
            multiArray.withUnsafeBytes { ptr in
                let src = ptr.bindMemory(to: Float32.self)
                readStridedElements(
                    dims: effectiveDims,
                    strides: strides,
                    output: &out
                ) { offset in
                    src[offset]
                }
            }
        case .double:
            multiArray.withUnsafeBytes { ptr in
                let src = ptr.bindMemory(to: Double.self)
                readStridedElements(
                    dims: effectiveDims,
                    strides: strides,
                    output: &out
                ) { offset in
                    Float(src[offset])
                }
            }
        default:
            throw Supertonic3Error.unsupportedTensorType(
                tensor: tensorName,
                rawType: dataType.rawValue
            )
        }
        return out
    }

    private static func writeStridedElements<T>(
        shape: [Int],
        strides: [Int],
        source: [T],
        destination: UnsafeMutableBufferPointer<T>
    ) {
        switch shape.count {
        case 1:
            let d0 = shape[0]
            let s0 = strides[0]
            for i0 in 0..<d0 {
                destination[i0 * s0] = source[i0]
            }
        case 2:
            let d0 = shape[0], d1 = shape[1]
            let s0 = strides[0], s1 = strides[1]
            for i0 in 0..<d0 {
                let srcRow = i0 * d1
                let dstRow = i0 * s0
                for i1 in 0..<d1 {
                    destination[dstRow + i1 * s1] = source[srcRow + i1]
                }
            }
        case 3:
            let d0 = shape[0], d1 = shape[1], d2 = shape[2]
            let s0 = strides[0], s1 = strides[1], s2 = strides[2]
            for i0 in 0..<d0 {
                let srcBase0 = i0 * d1 * d2
                let dstBase0 = i0 * s0
                for i1 in 0..<d1 {
                    let srcBase1 = srcBase0 + i1 * d2
                    let dstBase1 = dstBase0 + i1 * s1
                    if s2 == 1 {
                        for i2 in 0..<d2 {
                            destination[dstBase1 + i2] = source[srcBase1 + i2]
                        }
                    } else {
                        for i2 in 0..<d2 {
                            destination[dstBase1 + i2 * s2] = source[srcBase1 + i2]
                        }
                    }
                }
            }
        default:
            var indices = [Int](repeating: 0, count: shape.count)
            for flatIdx in 0..<source.count {
                var offset = 0
                for dim in 0..<shape.count {
                    offset += indices[dim] * strides[dim]
                }
                destination[offset] = source[flatIdx]
                var carryDim = shape.count - 1
                while carryDim >= 0 {
                    indices[carryDim] += 1
                    if indices[carryDim] < shape[carryDim] {
                        break
                    }
                    indices[carryDim] = 0
                    carryDim -= 1
                }
            }
        }
    }

    private static func readStridedElements(
        dims: [Int],
        strides: [Int],
        output: inout [Float],
        reader: (Int) -> Float
    ) {
        switch dims.count {
        case 1:
            let d0 = dims[0], s0 = strides[0]
            for i0 in 0..<d0 {
                output[i0] = reader(i0 * s0)
            }
        case 2:
            let d0 = dims[0], d1 = dims[1]
            let s0 = strides[0], s1 = strides[1]
            for i0 in 0..<d0 {
                let dstRow = i0 * d1
                let srcRow = i0 * s0
                if s1 == 1 {
                    for i1 in 0..<d1 {
                        output[dstRow + i1] = reader(srcRow + i1)
                    }
                } else {
                    for i1 in 0..<d1 {
                        output[dstRow + i1] = reader(srcRow + i1 * s1)
                    }
                }
            }
        case 3:
            let d0 = dims[0], d1 = dims[1], d2 = dims[2]
            let s0 = strides[0], s1 = strides[1], s2 = strides[2]
            for i0 in 0..<d0 {
                let dstBase0 = i0 * d1 * d2
                let srcBase0 = i0 * s0
                for i1 in 0..<d1 {
                    let dstBase1 = dstBase0 + i1 * d2
                    let srcBase1 = srcBase0 + i1 * s1
                    if s2 == 1 {
                        for i2 in 0..<d2 {
                            output[dstBase1 + i2] = reader(srcBase1 + i2)
                        }
                    } else {
                        for i2 in 0..<d2 {
                            output[dstBase1 + i2] = reader(srcBase1 + i2 * s2)
                        }
                    }
                }
            }
        default:
            var indices = [Int](repeating: 0, count: dims.count)
            for flatIdx in 0..<output.count {
                var offset = 0
                for dim in 0..<dims.count {
                    offset += indices[dim] * strides[dim]
                }
                output[flatIdx] = reader(offset)
                var carryDim = dims.count - 1
                while carryDim >= 0 {
                    indices[carryDim] += 1
                    if indices[carryDim] < dims[carryDim] {
                        break
                    }
                    indices[carryDim] = 0
                    carryDim -= 1
                }
            }
        }
    }
}

/// Pure-Swift flow-matching latent math, last-frame edge replication, and Float32 audio
/// conditioning for Supertonic 3 CoreML (`ADR-0016`).
enum Supertonic3PipelineMath {
    static let maxChunkDurationSec: Float = 30.0
    static let chunkSilenceSeconds: Float = 0.3

    struct SampledLatent: Equatable, Sendable {
        let noisyLatent: [Float]
        let latentMask: [Float]
        let validFrameCount: Int
        let wavSampleCount: Int
    }

    static func sampleNoisyLatent(
        durationSec: Float,
        config: Supertonic3Config,
        bucketSize: Int = Supertonic3TextProcessor.coreMlBucketSize,
        uniformRandom: () -> Double = { Double.random(in: 0..<1) }
    ) -> SampledLatent {
        let chunkSize = max(1, config.chunkSize)
        let latentDim = max(1, config.effectiveLatentDim)
        let maxBucketSamples = bucketSize * chunkSize
        let rawSamples = max(1, Int(durationSec * Float(config.sampleRate)))
        let wavSampleCount = min(maxBucketSamples, rawSamples)
        let validFrames = min(bucketSize, max(1, (wavSampleCount + chunkSize - 1) / chunkSize))

        var latent = [Float](repeating: 0, count: latentDim * bucketSize)
        var mask = [Float](repeating: 0, count: bucketSize)
        for t in 0..<validFrames {
            mask[t] = 1.0
        }

        // Box-Muller Gaussian sampling N(0, 1) masked to active [0 ..< validFrames] frames.
        for d in 0..<latentDim {
            let rowBase = d * bucketSize
            var t = 0
            while t < validFrames {
                let u1 = max(1e-7, uniformRandom())
                let u2 = uniformRandom()
                let mag = sqrt(-2.0 * log(u1))
                let angle = 2.0 * Double.pi * u2
                latent[rowBase + t] = Float(mag * cos(angle))
                if t + 1 < validFrames {
                    latent[rowBase + t + 1] = Float(mag * sin(angle))
                }
                t += 2
            }
        }

        return SampledLatent(
            noisyLatent: latent,
            latentMask: mask,
            validFrameCount: validFrames,
            wavSampleCount: wavSampleCount
        )
    }

    /// Replicates the final valid latent frame across `validFrameCount ..< bucketSize` for all
    /// channels before calling `vocoder.mlmodelc`, preventing Conv1D tail boundary clicks.
    static func replicateTailEdgeFrame(
        latent: [Float],
        channels: Int,
        bucketSize: Int,
        validFrameCount: Int
    ) -> [Float] {
        guard validFrameCount >= 1, validFrameCount < bucketSize else {
            return latent
        }
        guard latent.count == channels * bucketSize else {
            return latent
        }
        var padded = latent
        let edgeIndex = validFrameCount - 1
        for c in 0..<channels {
            let rowBase = c * bucketSize
            let edgeValue = padded[rowBase + edgeIndex]
            for t in validFrameCount..<bucketSize {
                padded[rowBase + t] = edgeValue
            }
        }
        return padded
    }

    static func conditionWaveformFloat32(
        _ rawSamples: [Float],
        sampleRateHz: Int
    ) -> [Float] {
        guard !rawSamples.isEmpty else { return [] }
        let safeRate = min(
            IosSpeechPackManifest.maxSampleRateHz,
            max(IosSpeechPackManifest.minSampleRateHz, sampleRateHz)
        )

        var sum: Double = 0
        var validCount = 0
        for s in rawSamples where s.isFinite {
            sum += Double(s)
            validCount += 1
        }
        let mean = validCount > 0 ? Float(sum / Double(validCount)) : 0

        var centered = [Float](repeating: 0, count: rawSamples.count)
        var peak: Float = 0
        for idx in rawSamples.indices {
            let raw = rawSamples[idx]
            let clean = raw.isFinite ? (raw - mean) : 0
            centered[idx] = clean
            peak = max(peak, abs(clean))
        }

        let gain: Float = peak > 0.78 ? (0.78 / peak) : 1.0
        let fadeInSamples = min(centered.count / 4, (safeRate * 10) / 1_000)
        let fadeOutSamples = min(centered.count / 4, (safeRate * 14) / 1_000)

        for idx in centered.indices {
            var sample = centered[idx] * gain
            if fadeInSamples > 0 && idx < fadeInSamples {
                let weight = Float(0.5 * (1.0 - cos(Double.pi * Double(idx + 1) / Double(fadeInSamples))))
                sample *= weight
            }
            let distFromEnd = centered.count - 1 - idx
            if fadeOutSamples > 0 && distFromEnd < fadeOutSamples {
                let weight = Float(0.5 * (1.0 - cos(Double.pi * Double(distFromEnd + 1) / Double(fadeOutSamples))))
                sample *= weight
            }
            let limited = abs(sample) > 0.90 ? Float(tanh(Double(sample))) : sample
            centered[idx] = min(1.0, max(-1.0, limited))
        }

        // Pad short DAC silence margins (15ms lead, 35ms trail) to prevent AVAudioEngine hardware clicks.
        let leadZeros = max(1, (safeRate * 15) / 1_000)
        let trailZeros = max(1, (safeRate * 35) / 1_000)
        var output = [Float](repeating: 0, count: leadZeros + centered.count + trailZeros)
        output.replaceSubrange(leadZeros..<(leadZeros + centered.count), with: centered)
        return output
    }
}

/// Testable model-pack executor seam wrapping CoreML `.mlmodelc` inference in production
/// and mockable in standalone `scripts/verify-ios-speech.swift`.
protocol Supertonic3ModelPackExecutor: AnyObject {
    func predictDuration(
        textIds: [Int32],
        styleDp: [Float],
        textMask: [Float],
        bucketSize: Int
    ) throws -> Float

    func encodeText(
        textIds: [Int32],
        styleTtl: [Float],
        textMask: [Float],
        bucketSize: Int
    ) throws -> [Float]

    func estimateVector(
        noisyLatent: [Float],
        textEmb: [Float],
        styleTtl: [Float],
        latentMask: [Float],
        textMask: [Float],
        currentStep: Float,
        totalStep: Float,
        bucketSize: Int
    ) throws -> [Float]

    func decodeVocoder(
        latent: [Float],
        wavSampleCount: Int,
        bucketSize: Int
    ) throws -> [Float]
}

final class CoreMlSupertonic3ModelPackExecutor: Supertonic3ModelPackExecutor {
    private let durationModel: MLModel
    private let textEncoderModel: MLModel
    private let vectorEstimatorModel: MLModel
    private let vocoderModel: MLModel

    init(
        durationUrl: URL,
        textEncoderUrl: URL,
        vectorEstimatorUrl: URL,
        vocoderUrl: URL,
        computeUnits: MLComputeUnits = .all
    ) throws {
        let config = MLModelConfiguration()
        config.computeUnits = computeUnits
        self.durationModel = try MLModel(contentsOf: durationUrl, configuration: config)
        self.textEncoderModel = try MLModel(contentsOf: textEncoderUrl, configuration: config)
        self.vectorEstimatorModel = try MLModel(contentsOf: vectorEstimatorUrl, configuration: config)
        self.vocoderModel = try MLModel(contentsOf: vocoderUrl, configuration: config)
    }

    func predictDuration(
        textIds: [Int32],
        styleDp: [Float],
        textMask: [Float],
        bucketSize: Int
    ) throws -> Float {
        let idsArray = try CoreMlMultiArraySupport.makeInt32Array(
            shape: [1, bucketSize],
            values: textIds,
            tensorName: "text_ids"
        )
        let styleArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 8, 16],
            values: styleDp,
            tensorName: "style_dp"
        )
        let maskArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 1, bucketSize],
            values: textMask,
            tensorName: "text_mask"
        )
        let provider = try MLDictionaryFeatureProvider(dictionary: [
            "text_ids": MLFeatureValue(multiArray: idsArray),
            "style_dp": MLFeatureValue(multiArray: styleArray),
            "text_mask": MLFeatureValue(multiArray: maskArray),
        ])
        let output = try runPrediction(model: durationModel, name: "duration_predictor", input: provider)
        guard let outArray = output.featureValue(for: "duration")?.multiArrayValue else {
            throw Supertonic3Error.predictionFailed(model: "duration_predictor", detail: "Thiếu output duration.")
        }
        let values = try CoreMlMultiArraySupport.readFloatArray(
            outArray,
            tensorName: "duration",
            expectedShape: [1]
        )
        return values[0]
    }

    func encodeText(
        textIds: [Int32],
        styleTtl: [Float],
        textMask: [Float],
        bucketSize: Int
    ) throws -> [Float] {
        let idsArray = try CoreMlMultiArraySupport.makeInt32Array(
            shape: [1, bucketSize],
            values: textIds,
            tensorName: "text_ids"
        )
        let styleArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 50, 256],
            values: styleTtl,
            tensorName: "style_ttl"
        )
        let maskArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 1, bucketSize],
            values: textMask,
            tensorName: "text_mask"
        )
        let provider = try MLDictionaryFeatureProvider(dictionary: [
            "text_ids": MLFeatureValue(multiArray: idsArray),
            "style_ttl": MLFeatureValue(multiArray: styleArray),
            "text_mask": MLFeatureValue(multiArray: maskArray),
        ])
        let output = try runPrediction(model: textEncoderModel, name: "text_encoder", input: provider)
        guard let outArray = output.featureValue(for: "text_emb")?.multiArrayValue else {
            throw Supertonic3Error.predictionFailed(model: "text_encoder", detail: "Thiếu output text_emb.")
        }
        return try CoreMlMultiArraySupport.readFloatArray(
            outArray,
            tensorName: "text_emb",
            expectedShape: [1, 256, bucketSize]
        )
    }

    func estimateVector(
        noisyLatent: [Float],
        textEmb: [Float],
        styleTtl: [Float],
        latentMask: [Float],
        textMask: [Float],
        currentStep: Float,
        totalStep: Float,
        bucketSize: Int
    ) throws -> [Float] {
        let noisyArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 144, bucketSize],
            values: noisyLatent,
            tensorName: "noisy_latent"
        )
        let textEmbArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 256, bucketSize],
            values: textEmb,
            tensorName: "text_emb"
        )
        let styleArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 50, 256],
            values: styleTtl,
            tensorName: "style_ttl"
        )
        let latentMaskArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 1, bucketSize],
            values: latentMask,
            tensorName: "latent_mask"
        )
        let textMaskArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 1, bucketSize],
            values: textMask,
            tensorName: "text_mask"
        )
        let currentStepArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1],
            values: [currentStep],
            tensorName: "current_step"
        )
        let totalStepArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1],
            values: [totalStep],
            tensorName: "total_step"
        )
        let provider = try MLDictionaryFeatureProvider(dictionary: [
            "noisy_latent": MLFeatureValue(multiArray: noisyArray),
            "text_emb": MLFeatureValue(multiArray: textEmbArray),
            "style_ttl": MLFeatureValue(multiArray: styleArray),
            "latent_mask": MLFeatureValue(multiArray: latentMaskArray),
            "text_mask": MLFeatureValue(multiArray: textMaskArray),
            "current_step": MLFeatureValue(multiArray: currentStepArray),
            "total_step": MLFeatureValue(multiArray: totalStepArray),
        ])
        let output = try runPrediction(model: vectorEstimatorModel, name: "vector_estimator", input: provider)
        guard let outArray = output.featureValue(for: "denoised_latent")?.multiArrayValue else {
            throw Supertonic3Error.predictionFailed(model: "vector_estimator", detail: "Thiếu output denoised_latent.")
        }
        return try CoreMlMultiArraySupport.readFloatArray(
            outArray,
            tensorName: "denoised_latent",
            expectedShape: [1, 144, bucketSize]
        )
    }

    func decodeVocoder(
        latent: [Float],
        wavSampleCount: Int,
        bucketSize: Int
    ) throws -> [Float] {
        let latentArray = try CoreMlMultiArraySupport.makeFloat32Array(
            shape: [1, 144, bucketSize],
            values: latent,
            tensorName: "latent"
        )
        let provider = try MLDictionaryFeatureProvider(dictionary: [
            "latent": MLFeatureValue(multiArray: latentArray),
        ])
        let output = try runPrediction(model: vocoderModel, name: "vocoder", input: provider)
        guard let outArray = output.featureValue(for: "wav_tts")?.multiArrayValue else {
            throw Supertonic3Error.predictionFailed(model: "vocoder", detail: "Thiếu output wav_tts.")
        }
        return try CoreMlMultiArraySupport.readFloatArray(
            outArray,
            tensorName: "wav_tts",
            expectedShape: nil,
            maxLastDimCount: wavSampleCount
        )
    }

    private func runPrediction(
        model: MLModel,
        name: String,
        input: MLFeatureProvider
    ) throws -> MLFeatureProvider {
        do {
            return try model.prediction(from: input)
        } catch {
            throw Supertonic3Error.predictionFailed(model: name, detail: error.localizedDescription)
        }
    }
}

/// Bounded in-memory LRU cache for conditioned 44.1 kHz Float32 mono PCM waveforms.
struct TtsPcmCacheKey: Hashable, Sendable {
    let packId: String
    let languageTag: String
    let voiceId: String
    let rateBucket: Int
    let normalizedText: String
}

struct CachedFloatPcmAudio: Sendable {
    let samples: [Float]
    let sampleRateHz: Int

    var byteSize: Int {
        samples.count * MemoryLayout<Float>.stride
    }
}

final class TtsPcmLruCache: @unchecked Sendable {
    static let defaultMaxEntries = 28
    static let defaultMaxTotalBytes = 16 * 1024 * 1024

    private let maxEntries: Int
    private let maxTotalBytes: Int
    private let lock = NSLock()
    private var entries: [TtsPcmCacheKey: CachedFloatPcmAudio] = [:]
    private var lruOrder: [TtsPcmCacheKey] = []
    private var totalBytesStorage: Int = 0

    init(
        maxEntries: Int = defaultMaxEntries,
        maxTotalBytes: Int = defaultMaxTotalBytes
    ) {
        self.maxEntries = max(1, maxEntries)
        self.maxTotalBytes = max(1, maxTotalBytes)
    }

    var entryCount: Int {
        lock.lock()
        defer { lock.unlock() }
        return entries.count
    }

    func get(_ key: TtsPcmCacheKey) -> CachedFloatPcmAudio? {
        lock.lock()
        defer { lock.unlock() }
        guard let value = entries[key] else {
            return nil
        }
        if let idx = lruOrder.firstIndex(of: key) {
            lruOrder.remove(at: idx)
            lruOrder.append(key)
        }
        return value
    }

    func put(_ key: TtsPcmCacheKey, audio: CachedFloatPcmAudio) {
        guard !audio.samples.isEmpty, audio.byteSize <= maxTotalBytes else {
            return
        }
        lock.lock()
        defer { lock.unlock() }
        if let existing = entries.removeValue(forKey: key) {
            totalBytesStorage = max(0, totalBytesStorage - existing.byteSize)
            if let idx = lruOrder.firstIndex(of: key) {
                lruOrder.remove(at: idx)
            }
        }
        entries[key] = audio
        lruOrder.append(key)
        totalBytesStorage += audio.byteSize

        while (entries.count > maxEntries || totalBytesStorage > maxTotalBytes), !lruOrder.isEmpty {
            let eldestKey = lruOrder.removeFirst()
            if let removed = entries.removeValue(forKey: eldestKey) {
                totalBytesStorage = max(0, totalBytesStorage - removed.byteSize)
            }
        }
    }

    func clear() {
        lock.lock()
        defer { lock.unlock() }
        entries.removeAll()
        lruOrder.removeAll()
        totalBytesStorage = 0
    }
}

/// Complete CoreML Supertonic 3 multi-chunk synthesis pipeline using an injected
/// `Supertonic3ModelPackExecutor`.
final class Supertonic3CoreMlTtsPipeline: @unchecked Sendable {
    typealias ExecutorFactory = (
        _ durationUrl: URL,
        _ textEncoderUrl: URL,
        _ vectorEstimatorUrl: URL,
        _ vocoderUrl: URL
    ) throws -> Supertonic3ModelPackExecutor

    private struct LoadedAssets {
        let config: Supertonic3Config
        let indexer: [Int32]
        let defaultStyle: Supertonic3VoiceStyle
        let stylesByVoiceName: [String: Supertonic3VoiceStyle]
        let durationUrl: URL
        let textEncoderUrl: URL
        let vectorEstimatorUrl: URL
        let vocoderUrl: URL
    }

    private let lock = NSLock()
    private var assetsByDir: [String: LoadedAssets] = [:]
    private var executorsByDir: [String: Supertonic3ModelPackExecutor] = [:]
    private let executorFactory: ExecutorFactory
    private let bucketSize: Int

    init(
        bucketSize: Int = Supertonic3TextProcessor.coreMlBucketSize,
        executorFactory: @escaping ExecutorFactory = { durationUrl, textEncoderUrl, vectorEstimatorUrl, vocoderUrl in
            try CoreMlSupertonic3ModelPackExecutor(
                durationUrl: durationUrl,
                textEncoderUrl: textEncoderUrl,
                vectorEstimatorUrl: vectorEstimatorUrl,
                vocoderUrl: vocoderUrl,
                computeUnits: .all
            )
        }
    ) {
        self.bucketSize = bucketSize
        self.executorFactory = executorFactory
    }

    func evictAll() {
        lock.lock()
        assetsByDir.removeAll()
        executorsByDir.removeAll()
        lock.unlock()
    }

    func synthesize(
        loadedPack: IosLoadedSpeechPack,
        text: String,
        languageTag: String,
        speechRate: Float,
        voiceId: String?,
        overrideDiffusionSteps: Int? = nil,
        isCancelled: () -> Bool = { false }
    ) throws -> (samples: [Float], sampleRateHz: Int) {
        let normalizedLang = languageTag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard Supertonic3TextProcessor.availableLangs.contains(normalizedLang) else {
            throw Supertonic3Error.unsupportedLanguage(languageTag)
        }
        guard loadedPack.manifest.runtime == IosSpeechPackManifest.runtimeCoreMl else {
            throw Supertonic3Error.invalidAssetFormat(
                "Runtime không khớp CoreML (\(loadedPack.manifest.runtime))."
            )
        }

        let packDir = URL(fileURLWithPath: loadedPack.directoryPath, isDirectory: true)
        let (assets, executor) = try loadAssetsAndExecutor(packDirectory: packDir, manifest: loadedPack.manifest)
        let chunks = try Supertonic3TextProcessor.splitChunksToFitBucket(
            rawText: text,
            langTag: normalizedLang,
            indexer: assets.indexer,
            maxTokens: bucketSize
        )
        if chunks.isEmpty {
            return ([], assets.config.sampleRate)
        }

        let style = resolveStyle(assets: assets, voiceId: voiceId)
        let safeSpeed = min(2.0, max(0.5, speechRate))
        let silenceSamples = max(
            0,
            Int(Supertonic3PipelineMath.chunkSilenceSeconds * Float(assets.config.sampleRate))
        )
        var chunkWaveforms: [[Float]] = []
        chunkWaveforms.reserveCapacity(chunks.count)
        var totalSamples = 0

        for (chunkIndex, chunk) in chunks.enumerated() {
            if isCancelled() {
                return ([], assets.config.sampleRate)
            }
            if !Supertonic3TextProcessor.containsSpeakableContent(chunk) {
                continue
            }
            let encoded = try Supertonic3TextProcessor.encodeTextToBucket(
                rawChunk: chunk,
                langTag: normalizedLang,
                indexer: assets.indexer,
                bucketSize: bucketSize
            )
            if encoded.mappedContentTokens == 0 || encoded.validTokenCount == 0 {
                throw Supertonic3Error.emptyEncodedTokens(normalizedLang)
            }

            // 1. Duration prediction
            let rawDuration = try executor.predictDuration(
                textIds: encoded.textIds,
                styleDp: style.dp.values,
                textMask: encoded.textMask,
                bucketSize: bucketSize
            )
            guard rawDuration.isFinite && rawDuration > 0 else {
                throw Supertonic3Error.invalidDuration(rawDuration)
            }
            let scaledDurationSec = min(
                Supertonic3PipelineMath.maxChunkDurationSec,
                max(0.05, rawDuration / safeSpeed)
            )
            if isCancelled() {
                return ([], assets.config.sampleRate)
            }

            // 2. Text encoding
            let textEmb = try executor.encodeText(
                textIds: encoded.textIds,
                styleTtl: style.ttl.values,
                textMask: encoded.textMask,
                bucketSize: bucketSize
            )
            if isCancelled() {
                return ([], assets.config.sampleRate)
            }

            // 3. Flow-matching denoising (4 steps for short chunks <= 25 chars, 3 for sentences)
            let steps = Supertonic3TextProcessor.resolveDiffusionSteps(
                for: chunk,
                overrideSteps: overrideDiffusionSteps
            )
            let sampled = Supertonic3PipelineMath.sampleNoisyLatent(
                durationSec: scaledDurationSec,
                config: assets.config,
                bucketSize: bucketSize
            )
            var xt = sampled.noisyLatent
            let totalStepFloat = Float(steps)
            for step in 0..<steps {
                if isCancelled() {
                    return ([], assets.config.sampleRate)
                }
                xt = try executor.estimateVector(
                    noisyLatent: xt,
                    textEmb: textEmb,
                    styleTtl: style.ttl.values,
                    latentMask: sampled.latentMask,
                    textMask: encoded.textMask,
                    currentStep: Float(step),
                    totalStep: totalStepFloat,
                    bucketSize: bucketSize
                )
            }
            if isCancelled() {
                return ([], assets.config.sampleRate)
            }

            // 4. Last-frame edge replication & Vocoder synthesis
            let paddedLatent = Supertonic3PipelineMath.replicateTailEdgeFrame(
                latent: xt,
                channels: assets.config.effectiveLatentDim,
                bucketSize: bucketSize,
                validFrameCount: sampled.validFrameCount
            )
            let rawWav = try executor.decodeVocoder(
                latent: paddedLatent,
                wavSampleCount: sampled.wavSampleCount,
                bucketSize: bucketSize
            )
            guard !rawWav.isEmpty else {
                throw Supertonic3Error.emptyWaveform
            }

            let trimmedCount = min(rawWav.count, sampled.wavSampleCount)
            var chunkSamples = [Float](repeating: 0, count: trimmedCount)
            for idx in 0..<trimmedCount {
                let s = rawWav[idx]
                chunkSamples[idx] = s.isFinite ? min(1.0, max(-1.0, s)) : 0
            }
            if chunkIndex > 0 && !chunkWaveforms.isEmpty {
                totalSamples += silenceSamples
            }
            totalSamples += chunkSamples.count
            chunkWaveforms.append(chunkSamples)
        }

        if chunkWaveforms.isEmpty {
            return ([], assets.config.sampleRate)
        }
        if chunkWaveforms.count == 1 {
            return (chunkWaveforms[0], assets.config.sampleRate)
        }
        var combined = [Float](repeating: 0, count: totalSamples)
        var cursor = 0
        for (idx, chunkAudio) in chunkWaveforms.enumerated() {
            if idx > 0 {
                cursor += silenceSamples
            }
            combined.replaceSubrange(cursor..<(cursor + chunkAudio.count), with: chunkAudio)
            cursor += chunkAudio.count
        }
        return (combined, assets.config.sampleRate)
    }

    private func resolveStyle(
        assets: LoadedAssets,
        voiceId: String?
    ) -> Supertonic3VoiceStyle {
        let key = voiceId?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() ?? ""
        return assets.stylesByVoiceName[key] ?? assets.defaultStyle
    }

    private func loadAssetsAndExecutor(
        packDirectory: URL,
        manifest: IosSpeechPackManifest
    ) throws -> (LoadedAssets, Supertonic3ModelPackExecutor) {
        let key = packDirectory.resolvingSymlinksInPath().standardizedFileURL.path
        lock.lock()
        let cachedAssets = assetsByDir[key]
        let cachedExecutor = executorsByDir[key]
        lock.unlock()

        if let cachedAssets, let cachedExecutor {
            return (cachedAssets, cachedExecutor)
        }

        let assets: LoadedAssets
        if let cachedAssets {
            assets = cachedAssets
        } else {
            assets = try loadPackAssets(packDirectory: packDirectory, manifest: manifest)
        }

        let executor: Supertonic3ModelPackExecutor
        if let cachedExecutor {
            executor = cachedExecutor
        } else {
            executor = try executorFactory(
                assets.durationUrl,
                assets.textEncoderUrl,
                assets.vectorEstimatorUrl,
                assets.vocoderUrl
            )
        }

        lock.lock()
        if !assetsByDir.isEmpty && assetsByDir[key] == nil {
            assetsByDir.removeAll()
            executorsByDir.removeAll()
        }
        assetsByDir[key] = assets
        executorsByDir[key] = executor
        lock.unlock()

        return (assets, executor)
    }

    private func loadPackAssets(
        packDirectory: URL,
        manifest: IosSpeechPackManifest
    ) throws -> LoadedAssets {
        let ttsJsonUrl = try requireRegularFile(in: packDirectory, relativePath: "tts.json")
        let indexerUrl: URL
        if let manifestTokensUrl = manifest.resolvedTokensFileUrl(in: packDirectory) {
            indexerUrl = manifestTokensUrl
        } else {
            indexerUrl = try requireRegularFile(in: packDirectory, relativePath: "unicode_indexer.json")
        }

        let durationUrl = try resolveModelBundleUrl(
            in: packDirectory,
            manifest: manifest,
            bundleName: "duration_predictor.mlmodelc"
        )
        let textEncoderUrl = try resolveModelBundleUrl(
            in: packDirectory,
            manifest: manifest,
            bundleName: "text_encoder.mlmodelc"
        )
        let vectorEstimatorUrl = try resolveModelBundleUrl(
            in: packDirectory,
            manifest: manifest,
            bundleName: "vector_estimator.mlmodelc"
        )
        let vocoderUrl = try resolveModelBundleUrl(
            in: packDirectory,
            manifest: manifest,
            bundleName: "vocoder.mlmodelc"
        )

        var styles: [String: Supertonic3VoiceStyle] = [:]
        let f1Url = packDirectory.appendingPathComponent("voice_styles/F1.json", isDirectory: false)
        if FileManager.default.fileExists(atPath: f1Url.path) {
            let f1Data = try Data(contentsOf: f1Url)
            styles["F1"] = try Supertonic3VoiceStyle.parseJson(f1Data)
        }
        let m1Url = packDirectory.appendingPathComponent("voice_styles/M1.json", isDirectory: false)
        if FileManager.default.fileExists(atPath: m1Url.path) {
            let m1Data = try Data(contentsOf: m1Url)
            styles["M1"] = try Supertonic3VoiceStyle.parseJson(m1Data)
        }
        guard let defaultStyle = styles["F1"] ?? styles["M1"] else {
            throw Supertonic3Error.missingAsset("voice_styles/F1.json hoặc voice_styles/M1.json")
        }

        let configData = try Data(contentsOf: ttsJsonUrl)
        let indexerData = try Data(contentsOf: indexerUrl)

        return LoadedAssets(
            config: try Supertonic3Config.parseJson(configData),
            indexer: try Supertonic3TextProcessor.parseUnicodeIndexer(indexerData),
            defaultStyle: defaultStyle,
            stylesByVoiceName: styles,
            durationUrl: durationUrl,
            textEncoderUrl: textEncoderUrl,
            vectorEstimatorUrl: vectorEstimatorUrl,
            vocoderUrl: vocoderUrl
        )
    }

    private func requireRegularFile(in packDir: URL, relativePath: String) throws -> URL {
        let candidate = packDir.appendingPathComponent(relativePath, isDirectory: false)
        let attrs: [FileAttributeKey: Any]
        do {
            attrs = try FileManager.default.attributesOfItem(atPath: candidate.path)
        } catch {
            throw Supertonic3Error.missingAsset(relativePath)
        }
        guard let fileType = attrs[.type] as? FileAttributeType,
              fileType == .typeRegular,
              let size = (attrs[.size] as? NSNumber)?.int64Value,
              size > 0 else {
            throw Supertonic3Error.missingAsset(relativePath)
        }
        return candidate
    }

    private func resolveModelBundleUrl(
        in packDir: URL,
        manifest: IosSpeechPackManifest,
        bundleName: String
    ) throws -> URL {
        let matchedRel = manifest.orderedModelFiles.first { rel in
            URL(fileURLWithPath: rel).lastPathComponent.caseInsensitiveCompare(bundleName) == .orderedSame
        } ?? "coreml/\(bundleName)"
        let url = packDir.appendingPathComponent(matchedRel, isDirectory: true)
        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir),
              isDir.boolValue else {
            throw Supertonic3Error.missingAsset(matchedRel)
        }
        return url
    }
}

/// Abstract audio output sink so `IosCoreMlSupertonic3TtsRunner` is unit-testable without hardware
/// audio output while production uses `AVAudioEngine` + `AVAudioPlayerNode`.
protocol IosFloatPcmAudioOutput: AnyObject {
    func play(
        samples: [Float],
        sampleRateHz: Int,
        generation: UInt64,
        isCurrentGeneration: @escaping (UInt64) -> Bool,
        onComplete: @escaping (String?) -> Void
    )

    func stopPlayback()
    func resetEngine()
}

final class IosAvAudioEnginePlayer: IosFloatPcmAudioOutput {
    private let lock = NSLock()
    private var engine = AVAudioEngine()
    private var playerNode = AVAudioPlayerNode()
    private var isPlayerAttached = false
    private var connectedSampleRateHz: Int = 0

    func play(
        samples: [Float],
        sampleRateHz: Int,
        generation: UInt64,
        isCurrentGeneration: @escaping (UInt64) -> Bool,
        onComplete: @escaping (String?) -> Void
    ) {
        guard !samples.isEmpty, sampleRateHz > 0 else {
            onComplete(nil)
            return
        }
        guard isCurrentGeneration(generation) else {
            onComplete(nil)
            return
        }

        configurePlaybackAudioSession()

        guard let format = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: Double(sampleRateHz),
            channels: 1,
            interleaved: false
        ) else {
            restoreAmbientAudioSession()
            onComplete(Supertonic3Error.audioEngineFailure("Không khởi tạo được AVAudioFormat.").localizedDescription)
            return
        }

        let frameCount = AVAudioFrameCount(samples.count)
        guard let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frameCount),
              let channelData = buffer.floatChannelData?[0] else {
            restoreAmbientAudioSession()
            onComplete(Supertonic3Error.audioEngineFailure("Không cấp phát được AVAudioPCMBuffer.").localizedDescription)
            return
        }
        buffer.frameLength = frameCount
        samples.withUnsafeBufferPointer { src in
            if let baseAddress = src.baseAddress {
                channelData.update(from: baseAddress, count: samples.count)
            }
        }

        lock.lock()
        guard isCurrentGeneration(generation) else {
            lock.unlock()
            restoreAmbientAudioSession()
            onComplete(nil)
            return
        }

        if !isPlayerAttached {
            engine.attach(playerNode)
            isPlayerAttached = true
        }
        if connectedSampleRateHz != sampleRateHz {
            engine.disconnectNodeOutput(playerNode)
            engine.connect(playerNode, to: engine.mainMixerNode, format: format)
            connectedSampleRateHz = sampleRateHz
        }
        playerNode.stop()

        if !engine.isRunning {
            engine.prepare()
            do {
                try engine.start()
            } catch {
                lock.unlock()
                restoreAmbientAudioSession()
                onComplete(Supertonic3Error.audioEngineFailure(error.localizedDescription).localizedDescription)
                return
            }
        }

        playerNode.scheduleBuffer(buffer, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            if let self, isCurrentGeneration(generation) {
                self.restoreAmbientAudioSession()
            }
            onComplete(nil)
        }
        playerNode.play()
        lock.unlock()
    }

    func stopPlayback() {
        lock.lock()
        if isPlayerAttached {
            playerNode.stop()
        }
        lock.unlock()
        restoreAmbientAudioSession()
    }

    func resetEngine() {
        lock.lock()
        if isPlayerAttached {
            playerNode.stop()
            engine.detach(playerNode)
            isPlayerAttached = false
        }
        if engine.isRunning {
            engine.stop()
        }
        engine.reset()
        connectedSampleRateHz = 0
        lock.unlock()
        restoreAmbientAudioSession()
    }

    private func configurePlaybackAudioSession() {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        if session.category == .playAndRecord || session.category == .record {
            return
        }
        if session.category != .playback {
            do {
                try session.setCategory(.playback, options: [.mixWithOthers])
            } catch {
                coreMlTtsLogger.warning(
                    "Không thể đặt AVAudioSession.playback: \(error.localizedDescription, privacy: .public)"
                )
            }
        }
        do {
            try session.setActive(true)
        } catch {
            coreMlTtsLogger.warning(
                "Không thể kích hoạt AVAudioSession cho phát âm: \(error.localizedDescription, privacy: .public)"
            )
        }
        #endif
    }

    private func restoreAmbientAudioSession() {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        if session.category == .playAndRecord || session.category == .record {
            return
        }
        if session.category != .ambient {
            do {
                try session.setCategory(.ambient, options: [.mixWithOthers])
                try session.setActive(true)
            } catch {
                coreMlTtsLogger.warning(
                    "Không thể khôi phục AVAudioSession.ambient: \(error.localizedDescription, privacy: .public)"
                )
            }
        }
        #endif
    }
}

/// Native iOS CoreML FP16 neural TTS runner executing `Supertone/supertonic-3` on Apple Neural
/// Engine (`MLComputeUnits.all`) with `TtsPcmLruCache`, serialized latest-wins cancellation,
/// `AVAudioEngine`/`AVAudioPlayerNode` 44.1 kHz Float32 playback, and memory-warning eviction
/// (ADR-0016).
final class IosCoreMlSupertonic3TtsRunner: NSObject, @unchecked Sendable {
    let sessionRegistry: IosSpeechPackSessionRegistry
    private let pipeline: Supertonic3CoreMlTtsPipeline
    private let audioOutput: IosFloatPcmAudioOutput
    private let pcmCache = TtsPcmLruCache()
    private let synthesisQueue = DispatchQueue(label: "com.wordway.ios.coreml.tts.serial", qos: .userInitiated)
    private let stateLock = NSLock()
    private var activeGeneration: UInt64 = 0
    private var pendingCompletions: [UInt64: (String?) -> Void] = [:]
    private var memoryWarningObserver: NSObjectProtocol?

    init(
        sessionRegistry: IosSpeechPackSessionRegistry = IosSpeechPackSessionRegistry(),
        pipeline: Supertonic3CoreMlTtsPipeline = Supertonic3CoreMlTtsPipeline(),
        audioOutput: IosFloatPcmAudioOutput = IosAvAudioEnginePlayer()
    ) {
        self.sessionRegistry = sessionRegistry
        self.pipeline = pipeline
        self.audioOutput = audioOutput
        super.init()
        #if canImport(UIKit) && os(iOS)
        self.memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            self?.evictSessions()
        }
        #endif
    }

    deinit {
        if let observer = memoryWarningObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        evictSessions()
    }

    var cachedPcmEntryCount: Int {
        pcmCache.entryCount
    }

    func speak(
        packId: String,
        directoryPath: String,
        text: String,
        languageTag: String,
        speechRate: Float,
        voiceId: String?,
        overrideDiffusionSteps: Int? = nil,
        completion: @escaping (String?) -> Void
    ) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            completion(nil)
            return
        }

        let (myGen, staleCallbacks) = claimNextGenerationAndRegister(completion)
        staleCallbacks.forEach { $0(nil) }
        audioOutput.stopPlayback()

        let normalizedLang = languageTag.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let cacheKey = TtsPcmCacheKey(
            packId: packId,
            languageTag: normalizedLang,
            voiceId: voiceId?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() ?? "",
            rateBucket: Int((min(2.0, max(0.5, speechRate)) * 100.0).rounded()),
            normalizedText: trimmed
        )

        synthesisQueue.async { [weak self] in
            guard let self else {
                completion(nil)
                return
            }
            guard self.isGenerationCurrent(myGen) else {
                self.completeOnce(generation: myGen, errorMessage: nil)
                return
            }

            do {
                let loadedPack = try self.sessionRegistry.loadPack(
                    packId: packId,
                    directoryPath: directoryPath
                )
                guard self.isGenerationCurrent(myGen) else {
                    self.completeOnce(generation: myGen, errorMessage: nil)
                    return
                }

                let readyAudio: CachedFloatPcmAudio
                if let cached = self.pcmCache.get(cacheKey) {
                    readyAudio = cached
                } else {
                    let (rawSamples, sampleRateHz) = try self.pipeline.synthesize(
                        loadedPack: loadedPack,
                        text: trimmed,
                        languageTag: normalizedLang,
                        speechRate: speechRate,
                        voiceId: voiceId,
                        overrideDiffusionSteps: overrideDiffusionSteps,
                        isCancelled: { [weak self] in
                            guard let self else { return true }
                            return !self.isGenerationCurrent(myGen)
                        }
                    )
                    guard self.isGenerationCurrent(myGen) else {
                        self.completeOnce(generation: myGen, errorMessage: nil)
                        return
                    }
                    guard !rawSamples.isEmpty else {
                        throw Supertonic3Error.emptyWaveform
                    }
                    let conditioned = Supertonic3PipelineMath.conditionWaveformFloat32(
                        rawSamples,
                        sampleRateHz: sampleRateHz
                    )
                    let cachedAudio = CachedFloatPcmAudio(
                        samples: conditioned,
                        sampleRateHz: sampleRateHz
                    )
                    self.pcmCache.put(cacheKey, audio: cachedAudio)
                    readyAudio = cachedAudio
                }

                guard self.isGenerationCurrent(myGen) else {
                    self.completeOnce(generation: myGen, errorMessage: nil)
                    return
                }

                self.audioOutput.play(
                    samples: readyAudio.samples,
                    sampleRateHz: readyAudio.sampleRateHz,
                    generation: myGen,
                    isCurrentGeneration: { [weak self] gen in
                        self?.isGenerationCurrent(gen) ?? false
                    },
                    onComplete: { [weak self] errorMessage in
                        self?.completeOnce(generation: myGen, errorMessage: errorMessage)
                    }
                )
            } catch {
                coreMlTtsLogger.warning(
                    "CoreML TTS fallback (\(packId, privacy: .public)): \(error.localizedDescription, privacy: .public)"
                )
                self.sessionRegistry.evictPack(packId: packId)
                self.completeOnce(generation: myGen, errorMessage: error.localizedDescription)
            }
        }
    }

    func stop() {
        let (_, staleCallbacks) = claimNextGenerationAndDrainOnly()
        staleCallbacks.forEach { $0(nil) }
        audioOutput.stopPlayback()
    }

    func evictSessions() {
        let (_, staleCallbacks) = claimNextGenerationAndDrainOnly()
        staleCallbacks.forEach { $0(nil) }
        audioOutput.resetEngine()
        pipeline.evictAll()
        pcmCache.clear()
        sessionRegistry.evictAllSessions()
    }

    private func claimNextGenerationAndRegister(
        _ completion: @escaping (String?) -> Void
    ) -> (generation: UInt64, staleCallbacks: [(String?) -> Void]) {
        stateLock.lock()
        activeGeneration &+= 1
        let nextGen = activeGeneration
        let stale = Array(pendingCompletions.values)
        pendingCompletions.removeAll()
        pendingCompletions[nextGen] = completion
        stateLock.unlock()
        return (nextGen, stale)
    }

    private func claimNextGenerationAndDrainOnly() -> (generation: UInt64, staleCallbacks: [(String?) -> Void]) {
        stateLock.lock()
        activeGeneration &+= 1
        let nextGen = activeGeneration
        let stale = Array(pendingCompletions.values)
        pendingCompletions.removeAll()
        stateLock.unlock()
        return (nextGen, stale)
    }

    private func isGenerationCurrent(_ generation: UInt64) -> Bool {
        stateLock.lock()
        let current = activeGeneration == generation
        stateLock.unlock()
        return current
    }

    private func completeOnce(generation: UInt64, errorMessage: String?) {
        stateLock.lock()
        let callback = pendingCompletions.removeValue(forKey: generation)
        stateLock.unlock()
        callback?(errorMessage)
    }
}

#if canImport(WordwayShared)
extension IosCoreMlSupertonic3TtsRunner: IosNeuralTtsBridge {
    func speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        completion: @escaping (String?) -> Void
    ) {
        speak(
            packId: pack.packId,
            directoryPath: pack.directoryPath,
            text: text,
            languageTag: Self.languageTag(for: language),
            speechRate: speechRate,
            voiceId: voiceId,
            completion: completion
        )
    }

    private static func languageTag(for language: LanguageCode) -> String {
        switch language {
        case .vi: return "vi"
        case .en: return "en"
        case .ja: return "ja"
        case .ko: return "ko"
        case .fr: return "fr"
        case .zh: return "zh"
        default: return "en"
        }
    }
}
#endif
