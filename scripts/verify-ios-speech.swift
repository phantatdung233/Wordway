import Compression
import CoreML
import Foundation

private func fail(_ message: String) -> Never {
    fputs("FAIL: \(message)\n", stderr)
    exit(1)
}

private func assertEqual<T: Equatable>(_ actual: T, _ expected: T, _ label: String) {
    if actual != expected {
        fail("\(label): expected \(expected), got \(actual)")
    }
}

private func assertAlmostEqual(_ actual: Float, _ expected: Float, tolerance: Float = 1e-3, _ label: String) {
    if abs(actual - expected) > tolerance {
        fail("\(label): expected \(expected) ± \(tolerance), got \(actual)")
    }
}

private func assertTrue(_ condition: Bool, _ label: String) {
    if !condition {
        fail(label)
    }
}

private func assertFalse(_ condition: Bool, _ label: String) {
    if condition {
        fail(label)
    }
}

private func assertNil<T>(_ value: T?, _ label: String) {
    if let value {
        fail("\(label): expected nil, got \(value)")
    }
}

private func assertNotNil<T>(_ value: T?, _ label: String) -> T {
    guard let value else {
        fail("\(label): expected non-nil value")
    }
    return value
}

private func assertThrows<E: Error>(
    _ label: String,
    match: (E) -> Bool,
    _ block: () throws -> Void
) {
    do {
        try block()
        fail("\(label): expected error of type \(E.self), but succeeded")
    } catch let error as E {
        if !match(error) {
            fail("\(label): unexpected error value \(error)")
        }
    } catch {
        fail("\(label): unexpected error type \(error)")
    }
}

private struct ZipTestEntry {
    let path: String
    let payload: Data
    let compressionMethod: UInt16
    let unixExternalAttributes: UInt32
    let overrideCrc32: UInt32?
    let overrideUncompressedSize: UInt32?

    init(
        path: String,
        payload: Data,
        compressionMethod: UInt16 = 0,
        unixExternalAttributes: UInt32 = 0,
        overrideCrc32: UInt32? = nil,
        overrideUncompressedSize: UInt32? = nil
    ) {
        self.path = path
        self.payload = payload
        self.compressionMethod = compressionMethod
        self.unixExternalAttributes = unixExternalAttributes
        self.overrideCrc32 = overrideCrc32
        self.overrideUncompressedSize = overrideUncompressedSize
    }
}

private enum TestZipBuilder {
    private static let crcTable: [UInt32] = {
        (0..<256).map { index in
            var value = UInt32(index)
            for _ in 0..<8 {
                if (value & 1) != 0 {
                    value = 0xEDB8_8320 ^ (value >> 1)
                } else {
                    value >>= 1
                }
            }
            return value
        }
    }()

    static func crc32(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xFFFF_FFFF
        for byte in data {
            let index = Int((crc ^ UInt32(byte)) & 0xFF)
            crc = crcTable[index] ^ (crc >> 8)
        }
        return crc ^ 0xFFFF_FFFF
    }

    static func deflateRaw(_ input: Data) -> Data {
        let streamPtr = UnsafeMutablePointer<compression_stream>.allocate(capacity: 1)
        defer { streamPtr.deallocate() }

        let initStatus = compression_stream_init(
            streamPtr,
            COMPRESSION_STREAM_ENCODE,
            COMPRESSION_ZLIB
        )
        assertEqual(initStatus, COMPRESSION_STATUS_OK, "Initialize raw DEFLATE encoder")
        defer { compression_stream_destroy(streamPtr) }

        let chunkSize = 16 * 1024
        let dstBuffer = UnsafeMutablePointer<UInt8>.allocate(capacity: chunkSize)
        defer { dstBuffer.deallocate() }

        var encoded = Data()
        input.withUnsafeBytes { rawSrc in
            let srcBase = rawSrc.bindMemory(to: UInt8.self).baseAddress
            streamPtr.pointee.src_ptr = srcBase ?? UnsafePointer<UInt8>(dstBuffer)
            streamPtr.pointee.src_size = input.count

            while true {
                streamPtr.pointee.dst_ptr = dstBuffer
                streamPtr.pointee.dst_size = chunkSize
                let status = compression_stream_process(
                    streamPtr,
                    Int32(COMPRESSION_STREAM_FINALIZE.rawValue)
                )
                let produced = chunkSize - streamPtr.pointee.dst_size
                if produced > 0 {
                    encoded.append(dstBuffer, count: produced)
                }
                if status == COMPRESSION_STATUS_END {
                    break
                }
                assertEqual(status, COMPRESSION_STATUS_OK, "Encode raw DEFLATE stream")
            }
        }
        return encoded
    }

    static func buildArchive(entries: [ZipTestEntry]) -> Data {
        var archive = Data()
        var centralDirectory = Data()

        for entry in entries {
            let nameData = Data(entry.path.utf8)
            let localHeaderOffset = UInt32(archive.count)
            let checksum = entry.overrideCrc32 ?? crc32(entry.payload)
            let compressedPayload: Data
            if entry.compressionMethod == 8 {
                compressedPayload = deflateRaw(entry.payload)
            } else {
                compressedPayload = entry.payload
            }

            let declaredUncompressedSize = entry.overrideUncompressedSize ?? UInt32(entry.payload.count)

            // Local File Header
            appendUInt32LE(&archive, 0x0403_4B50)
            appendUInt16LE(&archive, 20)
            appendUInt16LE(&archive, 0)
            appendUInt16LE(&archive, entry.compressionMethod)
            appendUInt16LE(&archive, 0)
            appendUInt16LE(&archive, 0)
            appendUInt32LE(&archive, checksum)
            appendUInt32LE(&archive, UInt32(compressedPayload.count))
            appendUInt32LE(&archive, declaredUncompressedSize)
            appendUInt16LE(&archive, UInt16(nameData.count))
            appendUInt16LE(&archive, 0)
            archive.append(nameData)
            archive.append(compressedPayload)

            // Central Directory Header
            appendUInt32LE(&centralDirectory, 0x0201_4B50)
            appendUInt16LE(&centralDirectory, (3 << 8) | 20)
            appendUInt16LE(&centralDirectory, 20)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, entry.compressionMethod)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt32LE(&centralDirectory, checksum)
            appendUInt32LE(&centralDirectory, UInt32(compressedPayload.count))
            appendUInt32LE(&centralDirectory, declaredUncompressedSize)
            appendUInt16LE(&centralDirectory, UInt16(nameData.count))
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt32LE(&centralDirectory, entry.unixExternalAttributes)
            appendUInt32LE(&centralDirectory, localHeaderOffset)
            centralDirectory.append(nameData)
        }

        let centralOffset = UInt32(archive.count)
        let centralSize = UInt32(centralDirectory.count)
        archive.append(centralDirectory)

        // End of Central Directory (EOCD)
        appendUInt32LE(&archive, 0x0605_4B50)
        appendUInt16LE(&archive, 0)
        appendUInt16LE(&archive, 0)
        appendUInt16LE(&archive, UInt16(entries.count))
        appendUInt16LE(&archive, UInt16(entries.count))
        appendUInt32LE(&archive, centralSize)
        appendUInt32LE(&archive, centralOffset)
        appendUInt16LE(&archive, 0)

        return archive
    }

    private static func appendUInt16LE(_ buffer: inout Data, _ value: UInt16) {
        buffer.append(UInt8(value & 0xFF))
        buffer.append(UInt8((value >> 8) & 0xFF))
    }

    private static func appendUInt32LE(_ buffer: inout Data, _ value: UInt32) {
        buffer.append(UInt8(value & 0xFF))
        buffer.append(UInt8((value >> 8) & 0xFF))
        buffer.append(UInt8((value >> 16) & 0xFF))
        buffer.append(UInt8((value >> 24) & 0xFF))
    }
}

private final class LockedRecorder: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String] = []

    func record(_ value: String) {
        lock.lock()
        items.append(value)
        lock.unlock()
    }

    var snapshot: [String] {
        lock.lock()
        defer { lock.unlock() }
        return items
    }
}

private final class MockSupertonic3Executor: Supertonic3ModelPackExecutor, @unchecked Sendable {
    private let lock = NSLock()
    var durationSeconds: Float = 0.8
    var throwOnDurationError: Error? = nil
    var durationCallCount = 0
    var textEncoderCallCount = 0
    var vectorStepHistory: [(currentStep: Float, totalStep: Float)] = []
    var vocoderInputs: [[Float]] = []
    var vocoderWavSampleCounts: [Int] = []

    func predictDuration(
        textIds: [Int32],
        styleDp: [Float],
        textMask: [Float],
        bucketSize: Int
    ) throws -> Float {
        assertEqual(textIds.count, bucketSize, "Mock predictDuration textIds length")
        assertEqual(textMask.count, bucketSize, "Mock predictDuration textMask length")
        assertEqual(styleDp.count, 8 * 16, "Mock predictDuration styleDp length")
        lock.lock()
        durationCallCount += 1
        let err = throwOnDurationError
        let dur = durationSeconds
        lock.unlock()
        if let err { throw err }
        return dur
    }

    func encodeText(
        textIds: [Int32],
        styleTtl: [Float],
        textMask: [Float],
        bucketSize: Int
    ) throws -> [Float] {
        assertEqual(textIds.count, bucketSize, "Mock encodeText textIds length")
        assertEqual(styleTtl.count, 50 * 256, "Mock encodeText styleTtl length")
        assertEqual(textMask.count, bucketSize, "Mock encodeText textMask length")
        lock.lock()
        textEncoderCallCount += 1
        lock.unlock()
        return [Float](repeating: 0.25, count: 256 * bucketSize)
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
        assertEqual(noisyLatent.count, 144 * bucketSize, "Mock estimateVector noisyLatent length")
        assertEqual(textEmb.count, 256 * bucketSize, "Mock estimateVector textEmb length")
        assertEqual(styleTtl.count, 50 * 256, "Mock estimateVector styleTtl length")
        assertEqual(latentMask.count, bucketSize, "Mock estimateVector latentMask length")
        assertEqual(textMask.count, bucketSize, "Mock estimateVector textMask length")
        lock.lock()
        vectorStepHistory.append((currentStep, totalStep))
        lock.unlock()

        // Emit distinct per-channel & per-active-frame marker values so edge replication is verifiable.
        var denoised = [Float](repeating: 0, count: 144 * bucketSize)
        for c in 0..<144 {
            let rowBase = c * bucketSize
            for t in 0..<bucketSize where latentMask[t] > 0.5 {
                denoised[rowBase + t] = Float(c + 1) * 0.01 + Float(t + 1) * 0.001
            }
        }
        return denoised
    }

    func decodeVocoder(
        latent: [Float],
        wavSampleCount: Int,
        bucketSize: Int
    ) throws -> [Float] {
        assertEqual(latent.count, 144 * bucketSize, "Mock decodeVocoder latent length")
        lock.lock()
        vocoderInputs.append(latent)
        vocoderWavSampleCounts.append(wavSampleCount)
        lock.unlock()
        return (0..<wavSampleCount).map { idx in
            0.2 * sin(Float(idx) * 0.05)
        }
    }
}

private final class RecordingFloatAudioOutput: IosFloatPcmAudioOutput, @unchecked Sendable {
    private let lock = NSLock()
    var playedCalls: [(sampleCount: Int, sampleRateHz: Int, generation: UInt64)] = []
    var stopCount = 0
    var resetCount = 0

    func play(
        samples: [Float],
        sampleRateHz: Int,
        generation: UInt64,
        isCurrentGeneration: @escaping (UInt64) -> Bool,
        onComplete: @escaping (String?) -> Void
    ) {
        lock.lock()
        playedCalls.append((samples.count, sampleRateHz, generation))
        lock.unlock()
        _ = isCurrentGeneration(generation)
        onComplete(nil)
    }

    func stopPlayback() {
        lock.lock()
        stopCount += 1
        lock.unlock()
    }

    func resetEngine() {
        lock.lock()
        resetCount += 1
        lock.unlock()
    }
}

private enum CoreMlFixtureHelper {
    static let supertonicPackId = "tts-supertonic3-multilang-v1"

    static func buildSampleIndexerData() -> Data {
        var table = [Int](repeating: -1, count: 8192)
        let chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,!?;:'\"- <>/"
        var nextId = 1
        for scalar in chars.unicodeScalars {
            table[Int(scalar.value)] = nextId
            nextId += 1
        }
        // Combining diacritics (NFKD)
        for cp in 0x0300...0x036F {
            table[cp] = nextId
            nextId += 1
        }
        // Japanese Hiragana / punctuation + Korean Hangul sample codepoints
        for cp in [0x3042, 0x3044, 0x3046, 0x3002, 0xC548, 0xB155] {
            if cp < table.count {
                table[cp] = nextId
                nextId += 1
            }
        }
        return try! JSONSerialization.data(withJSONObject: table, options: [])
    }

    static func buildSampleTtsConfigData() -> Data {
        Data(
            """
            {
              "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
              "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 }
            }
            """.utf8
        )
    }

    static func buildSampleVoiceStyleData(seedOffset: Float = 0.01) -> Data {
        let ttlRow = (0..<256).map { String(format: "%.4f", seedOffset + Float($0) * 0.0001) }
        let ttlMatrix = Array(repeating: ttlRow, count: 50)
        let dpRow = (0..<16).map { String(format: "%.4f", seedOffset + Float($0) * 0.001) }
        let dpMatrix = Array(repeating: dpRow, count: 8)
        let obj: [String: Any] = [
            "style_ttl": [
                "dims": [1, 50, 256],
                "data": [ttlMatrix.map { $0.map { Double($0)! } }],
            ],
            "style_dp": [
                "dims": [1, 8, 16],
                "data": [dpMatrix.map { $0.map { Double($0)! } }],
            ],
        ]
        return try! JSONSerialization.data(withJSONObject: obj, options: [])
    }

    static func buildCoreMlManifestData(packId: String = supertonicPackId) -> Data {
        Data(
            """
            {
              "pack_id": "\(packId)",
              "runtime": "coreml",
              "model_files": [
                "coreml/duration_predictor.mlmodelc",
                "coreml/text_encoder.mlmodelc",
                "coreml/vector_estimator.mlmodelc",
                "coreml/vocoder.mlmodelc"
              ],
              "sample_rate_hz": 44100,
              "buckets": [160],
              "tokens_file": "unicode_indexer.json",
              "entry_model": "coreml/text_encoder.mlmodelc"
            }
            """.utf8
        )
    }

    static func createFakeCoreMlPackDirectory(at dir: URL, packId: String = supertonicPackId) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: dir.appendingPathComponent("voice_styles", isDirectory: true), withIntermediateDirectories: true)
        for modelName in ["duration_predictor", "text_encoder", "vector_estimator", "vocoder"] {
            let modelDir = dir.appendingPathComponent("coreml/\(modelName).mlmodelc", isDirectory: true)
            let weightsDir = modelDir.appendingPathComponent("weights", isDirectory: true)
            let analyticsDir = modelDir.appendingPathComponent("analytics", isDirectory: true)
            try fm.createDirectory(at: weightsDir, withIntermediateDirectories: true)
            try fm.createDirectory(at: analyticsDir, withIntermediateDirectories: true)
            try Data("MIL-HEADER-\(modelName)".utf8).write(to: modelDir.appendingPathComponent("model.mil"))
            try Data("COREMLDATA-\(modelName)".utf8).write(to: modelDir.appendingPathComponent("coremldata.bin"))
            try Data("METADATA-\(modelName)".utf8).write(to: modelDir.appendingPathComponent("metadata.json"))
            try Data("WEIGHTS-\(modelName)".utf8).write(to: weightsDir.appendingPathComponent("weight.bin"))
            try Data("ANALYTICS-\(modelName)".utf8).write(to: analyticsDir.appendingPathComponent("coremldata.bin"))
        }
        try buildCoreMlManifestData(packId: packId).write(to: dir.appendingPathComponent("manifest.json"))
        try buildSampleTtsConfigData().write(to: dir.appendingPathComponent("tts.json"))
        try buildSampleIndexerData().write(to: dir.appendingPathComponent("unicode_indexer.json"))
        try buildSampleVoiceStyleData(seedOffset: 0.01).write(to: dir.appendingPathComponent("voice_styles/F1.json"))
        try buildSampleVoiceStyleData(seedOffset: 0.02).write(to: dir.appendingPathComponent("voice_styles/M1.json"))
    }
}

@main
struct VerifyIosSpeech {
    private static let ttsSupertonic3PackId = "tts-supertonic3-multilang-v1"

    static func main() {
        let repoRootPath = CommandLine.arguments.dropFirst().first ?? FileManager.default.currentDirectoryPath
        let repoRootUrl = URL(fileURLWithPath: repoRootPath, isDirectory: true)
        let tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("wordway-ios-speech-\(UUID().uuidString)", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
        } catch {
            fail("Failed to create temp directory: \(error)")
        }
        defer {
            try? FileManager.default.removeItem(at: tempRoot)
        }

        verifyCoreMlArchiveExtraction(in: tempRoot)
        verifyFailClosedZipSecurityAndCorruption(in: tempRoot)
        verifyManifestValidation(in: tempRoot, repoRootUrl: repoRootUrl)
        verifySessionRegistryAndObsoleteCleanup(in: tempRoot)
        verifySupertonic3TextNormalizerAndBucketChunker()
        verifyFloat16StridedMultiArrayAndLatentMath()
        verifyCoreMlPipelineStepsCacheAndFallback(in: tempRoot)
        print("iOS CoreML Supertonic 3 TTS, ZIP archive guards, SpeechPackManifest round-trip, obsolete cleanup & Float16 stride checks passed.")
    }

    private static func verifyCoreMlArchiveExtraction(in root: URL) {
        let fm = FileManager.default
        let verifiedSha = String(repeating: "a", count: 64)

        // Exact 25-entry CoreML FP16 archive shape matching scripts/export-supertonic3-mobile.py
        var entries: [ZipTestEntry] = [
            ZipTestEntry(path: "manifest.json", payload: CoreMlFixtureHelper.buildCoreMlManifestData(), compressionMethod: 8),
            ZipTestEntry(path: "tts.json", payload: CoreMlFixtureHelper.buildSampleTtsConfigData(), compressionMethod: 8),
            ZipTestEntry(path: "unicode_indexer.json", payload: CoreMlFixtureHelper.buildSampleIndexerData(), compressionMethod: 8),
            ZipTestEntry(path: "voice_styles/F1.json", payload: CoreMlFixtureHelper.buildSampleVoiceStyleData(seedOffset: 0.01), compressionMethod: 8),
            ZipTestEntry(path: "voice_styles/M1.json", payload: CoreMlFixtureHelper.buildSampleVoiceStyleData(seedOffset: 0.02), compressionMethod: 8),
        ]
        for modelName in ["duration_predictor", "text_encoder", "vector_estimator", "vocoder"] {
            let base = "coreml/\(modelName).mlmodelc"
            entries.append(ZipTestEntry(path: "\(base)/model.mil", payload: Data("MIL-\(modelName)".utf8), compressionMethod: 8))
            entries.append(ZipTestEntry(path: "\(base)/coremldata.bin", payload: Data("BIN-\(modelName)".utf8), compressionMethod: 8))
            entries.append(ZipTestEntry(path: "\(base)/metadata.json", payload: Data("{\"name\":\"\(modelName)\"}".utf8), compressionMethod: 8))
            entries.append(ZipTestEntry(
                path: "\(base)/weights/weight.bin",
                payload: Data(String(repeating: "COREML-FP16-WEIGHTS-\(modelName)-", count: 4000).utf8),
                compressionMethod: 8
            ))
            entries.append(ZipTestEntry(path: "\(base)/analytics/coremldata.bin", payload: Data("ANA-\(modelName)".utf8), compressionMethod: 8))
        }
        assertEqual(entries.count, 25, "CoreML archive fixture must have 25 regular file entries")

        let zipBytes = TestZipBuilder.buildArchive(entries: entries)
        let zipUrl = root.appendingPathComponent("supertonic3-coreml.zip")
        let destDir = root.appendingPathComponent("packs/\(ttsSupertonic3PackId)", isDirectory: true)
        let stagingDir = root.appendingPathComponent(
            "packs/\(ttsSupertonic3PackId)\(IosZipArchiveExtractor.stagingSuffix)",
            isDirectory: true
        )

        do {
            // Pre-populate stale file to confirm atomic replacement removes old ONNX artifacts.
            try fm.createDirectory(at: destDir.appendingPathComponent("onnx", isDirectory: true), withIntermediateDirectories: true)
            let staleOnnx = destDir.appendingPathComponent("onnx/vocoder.onnx")
            try Data("stale-onnx".utf8).write(to: staleOnnx)

            try zipBytes.write(to: zipUrl)
            let extractedPath = try IosZipArchiveExtractor.extractArchiveAtomically(
                archiveUrl: zipUrl,
                destinationDir: destDir,
                verifiedSha256: "  \(verifiedSha.uppercased()) \n"
            )
            assertEqual(extractedPath, destDir.path, "CoreML ZIP returns destination path")
            assertFalse(fm.fileExists(atPath: stagingDir.path), "CoreML ZIP cleans up .extracting staging directory")
            assertFalse(fm.fileExists(atPath: staleOnnx.path), "Atomic replacement removes stale ONNX files")

            assertEqual(
                IosZipArchiveExtractor.verifiedDirectoryPath(
                    at: destDir,
                    expectedSha256: verifiedSha.uppercased()
                ),
                destDir.path,
                "verifiedDirectoryPath succeeds on matching digest"
            )
            assertNil(
                IosZipArchiveExtractor.verifiedDirectoryPath(
                    at: destDir,
                    expectedSha256: String(repeating: "f", count: 64)
                ),
                "verifiedDirectoryPath rejects mismatched digest"
            )

            let resourceValues = try destDir.resourceValues(forKeys: [.isExcludedFromBackupKey])
            assertEqual(
                resourceValues.isExcludedFromBackup,
                true,
                "Extracted CoreML directory sets isExcludedFromBackup == true"
            )

            let manifest = try IosSpeechPackManifest.loadAndValidate(
                in: destDir,
                expectedPackId: ttsSupertonic3PackId
            )
            assertEqual(manifest.runtime, IosSpeechPackManifest.runtimeCoreMl, "Extracted CoreML manifest runtime")
            assertEqual(manifest.buckets, [160], "Extracted CoreML manifest buckets == [160]")
            assertEqual(manifest.orderedModelFiles.first, "coreml/text_encoder.mlmodelc", "entry_model leads orderedModelFiles")
            assertEqual(manifest.orderedModelFiles.count, 4, "All 4 CoreML .mlmodelc bundles present")
        } catch {
            fail("CoreML ZIP extraction threw unexpected error: \(error)")
        }
    }

    private static func verifyFailClosedZipSecurityAndCorruption(in root: URL) {
        let fm = FileManager.default
        let sha = String(repeating: "c", count: 64)
        let badDir = root.appendingPathComponent("bad-archives", isDirectory: true)
        do {
            try fm.createDirectory(at: badDir, withIntermediateDirectories: true)
        } catch {
            fail("Failed to create bad-archives dir: \(error)")
        }

        func expectRejected(
            name: String,
            bytes: Data,
            verifiedSha256: String = sha,
            match: (IosZipArchiveError) -> Bool
        ) {
            let zipUrl = badDir.appendingPathComponent("\(name).zip")
            let destDir = badDir.appendingPathComponent("dest-\(name)", isDirectory: true)
            let stagingDir = badDir.appendingPathComponent(
                "dest-\(name)\(IosZipArchiveExtractor.stagingSuffix)",
                isDirectory: true
            )
            do {
                try bytes.write(to: zipUrl)
            } catch {
                fail("Failed writing fixture \(name): \(error)")
            }
            assertThrows("Reject \(name)", match: match) {
                try IosZipArchiveExtractor.extractArchiveAtomically(
                    archiveUrl: zipUrl,
                    destinationDir: destDir,
                    verifiedSha256: verifiedSha256
                )
            }
            assertFalse(fm.fileExists(atPath: stagingDir.path), "Staging dir cleaned up on \(name)")
            assertFalse(fm.fileExists(atPath: destDir.path), "Destination dir not created on \(name)")
        }

        // 1. Zip-slip traversal
        expectRejected(
            name: "zip-slip",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: "../../evil.txt", payload: Data("pwn".utf8), compressionMethod: 0),
            ])
        ) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }
        assertFalse(fm.fileExists(atPath: root.appendingPathComponent("evil.txt").path), "Zip-slip never writes outside root")

        // 2. Absolute entry path
        expectRejected(
            name: "abs-path",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: "/etc/passwd", payload: Data("root:x:0:0".utf8), compressionMethod: 0),
            ])
        ) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 3. Marker file smuggling
        expectRejected(
            name: "marker-smuggle",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: IosZipArchiveExtractor.verifiedMarkerFileName, payload: Data("fake\n".utf8), compressionMethod: 0),
            ])
        ) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 4. Dot-prefixed marker smuggling
        expectRejected(
            name: "dot-marker-smuggle",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: "./\(IosZipArchiveExtractor.verifiedMarkerFileName)", payload: Data("fake\n".utf8), compressionMethod: 0),
            ])
        ) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 5. Unix symlink entry
        expectRejected(
            name: "symlink",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(
                    path: "coreml/model.mlmodelc/model.mil",
                    payload: Data("/etc/hosts".utf8),
                    compressionMethod: 0,
                    unixExternalAttributes: UInt32(0o120_777) << 16
                ),
            ])
        ) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 6. Empty 0-byte archive
        expectRejected(name: "empty", bytes: Data()) {
            $0 == .emptyArchive
        }

        // 7. Directory-only archive (0 file entries)
        expectRejected(
            name: "dir-only",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: "coreml/", payload: Data(), compressionMethod: 0),
            ])
        ) {
            $0 == .emptyArchive
        }

        // 8. Corrupt & truncated archives
        expectRejected(name: "corrupt", bytes: Data("NOT-A-VALID-ZIP-ARCHIVE-123456".utf8)) {
            if case .invalidArchive = $0 { return true }
            return false
        }

        let validBytes = TestZipBuilder.buildArchive(entries: [
            ZipTestEntry(path: "tts.json", payload: Data("{\"ae\":{}}".utf8), compressionMethod: 8),
        ])
        expectRejected(name: "truncated", bytes: Data(validBytes.prefix(max(1, validBytes.count / 2)))) {
            if case .invalidArchive = $0 { return true }
            return false
        }

        // 10. CRC-32 mismatch & blank digest
        expectRejected(
            name: "crc-mismatch",
            bytes: TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: "tts.json", payload: Data("payload".utf8), compressionMethod: 0, overrideCrc32: 0xDEAD_BEEF),
            ])
        ) {
            if case .checksumMismatch = $0 { return true }
            return false
        }
        expectRejected(name: "blank-digest", bytes: validBytes, verifiedSha256: "  ") {
            $0 == .invalidVerifiedDigest
        }

        // 11. ZIP-bomb quota & entry-count > 512
        let bombPayload = Data(repeating: 0x41, count: 256 * 1024)
        let honestBombUrl = badDir.appendingPathComponent("honest-bomb.zip")
        do {
            try TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(path: "weights.bin", payload: bombPayload, compressionMethod: 8),
            ]).write(to: honestBombUrl)
        } catch {
            fail("Failed writing honest bomb: \(error)")
        }
        assertThrows("Reject ZIP-bomb exceeding maxExtractedBytes", match: { (err: IosZipArchiveError) in
            if case .quotaExceeded = err { return true }
            return false
        }) {
            try IosZipArchiveExtractor.extractArchiveAtomically(
                archiveUrl: honestBombUrl,
                destinationDir: badDir.appendingPathComponent("dest-bomb", isDirectory: true),
                verifiedSha256: sha,
                maxExtractedBytes: 128 * 1024
            )
        }

        let spoofedBombUrl = badDir.appendingPathComponent("spoofed-bomb.zip")
        do {
            try TestZipBuilder.buildArchive(entries: [
                ZipTestEntry(
                    path: "spoofed.bin",
                    payload: bombPayload,
                    compressionMethod: 8,
                    overrideUncompressedSize: 100 * 1024
                ),
            ]).write(to: spoofedBombUrl)
        } catch {
            fail("Failed writing spoofed bomb: \(error)")
        }
        assertThrows("Reject spoofed Deflate bomb", match: { (err: IosZipArchiveError) in
            if case .quotaExceeded = err { return true }
            return false
        }) {
            try IosZipArchiveExtractor.extractArchiveAtomically(
                archiveUrl: spoofedBombUrl,
                destinationDir: badDir.appendingPathComponent("dest-spoofed-bomb", isDirectory: true),
                verifiedSha256: sha,
                maxExtractedBytes: 100 * 1024
            )
        }

        let overEntryLimit = IosZipArchiveExtractor.defaultMaxEntryCount + 3
        let manyEntries = (0..<overEntryLimit).map { idx in
            ZipTestEntry(path: "f\(idx).txt", payload: Data([1]), compressionMethod: 0)
        }
        expectRejected(name: "entry-count-bomb", bytes: TestZipBuilder.buildArchive(entries: manyEntries)) {
            if case .quotaExceeded = $0 { return true }
            return false
        }
    }

    private static func verifyManifestValidation(in root: URL, repoRootUrl: URL) {
        let fm = FileManager.default
        let manifestsRoot = root.appendingPathComponent("manifests", isDirectory: true)

        // 1. Canonical shared fixture contracts/fixtures/speech-pack-manifest.json (litert .tflite + round-trip)
        let sharedFixtureUrl = repoRootUrl.appendingPathComponent("contracts/fixtures/speech-pack-manifest.json")
        guard fm.fileExists(atPath: sharedFixtureUrl.path) else {
            fail("Missing shared fixture at \(sharedFixtureUrl.path)")
        }
        let sharedFixtureDir = manifestsRoot.appendingPathComponent("shared-litert", isDirectory: true)
        do {
            try fm.createDirectory(
                at: sharedFixtureDir.appendingPathComponent("litert", isDirectory: true),
                withIntermediateDirectories: true
            )
            let fixtureData = try Data(contentsOf: sharedFixtureUrl)
            try fixtureData.write(to: sharedFixtureDir.appendingPathComponent("manifest.json"))
            for rel in [
                "litert/duration_predictor.tflite",
                "litert/text_encoder.tflite",
                "litert/vector_estimator.tflite",
                "litert/vocoder.tflite",
            ] {
                try Data("tflite-bytes".utf8).write(to: sharedFixtureDir.appendingPathComponent(rel))
            }
            try Data("[]".utf8).write(to: sharedFixtureDir.appendingPathComponent("unicode_indexer.json"))

            let parsedLiteRt = try IosSpeechPackManifest.loadAndValidate(
                in: sharedFixtureDir,
                expectedPackId: ttsSupertonic3PackId
            )
            assertEqual(parsedLiteRt.packId, ttsSupertonic3PackId, "Shared fixture pack_id")
            assertEqual(parsedLiteRt.runtime, "litert", "Shared fixture runtime")
            assertEqual(parsedLiteRt.sampleRateHz, 44_100, "Shared fixture sample_rate_hz")
            assertEqual(parsedLiteRt.buckets, [32, 64, 96, 160], "Shared fixture buckets")
            assertEqual(parsedLiteRt.tokensFile, "unicode_indexer.json", "Shared fixture tokens_file")
            assertEqual(parsedLiteRt.entryModel, "litert/text_encoder.tflite", "Shared fixture entry_model")
            assertEqual(parsedLiteRt.orderedModelFiles.first, "litert/text_encoder.tflite", "entry_model leads")
            assertEqual(parsedLiteRt.orderedModelFiles.count, 4, "4 distinct tflite models")

            let roundTrippedData = try JSONEncoder().encode(parsedLiteRt)
            let reparsed = try IosSpeechPackManifest.parseJsonData(roundTrippedData)
            assertEqual(reparsed, parsedLiteRt, "SpeechPackManifest round-trip JSON parity")
        } catch {
            fail("Shared LiteRT fixture failed validation: \(error)")
        }

        // 2. CoreML .mlmodelc bundle manifest round-trip
        let coreMlDir = manifestsRoot.appendingPathComponent("coreml-valid", isDirectory: true)
        do {
            try CoreMlFixtureHelper.createFakeCoreMlPackDirectory(at: coreMlDir)
            let parsedCoreMl = try IosSpeechPackManifest.loadAndValidate(
                in: coreMlDir,
                expectedPackId: ttsSupertonic3PackId
            )
            assertEqual(parsedCoreMl.runtime, "coreml", "CoreML manifest runtime")
            assertEqual(parsedCoreMl.buckets, [160], "CoreML manifest buckets")
            assertEqual(parsedCoreMl.orderedModelFiles.first, "coreml/text_encoder.mlmodelc", "CoreML entry_model leads")
            let roundTripped = try IosSpeechPackManifest.parseJsonData(try JSONEncoder().encode(parsedCoreMl))
            assertEqual(roundTripped, parsedCoreMl, "CoreML SpeechPackManifest round-trip")
        } catch {
            fail("CoreML manifest validation failed: \(error)")
        }

        // 3. Reject 0-byte / empty .mlmodelc bundle & 0-byte tokens_file
        let emptyBundleDir = manifestsRoot.appendingPathComponent("empty-mlmodelc", isDirectory: true)
        do {
            try fm.createDirectory(
                at: emptyBundleDir.appendingPathComponent("coreml/text_encoder.mlmodelc", isDirectory: true),
                withIntermediateDirectories: true
            )
            try Data("[]".utf8).write(to: emptyBundleDir.appendingPathComponent("unicode_indexer.json"))
            try Data(
                """
                {
                  "pack_id": "tts-supertonic3-multilang-v1",
                  "runtime": "coreml",
                  "model_files": ["coreml/text_encoder.mlmodelc"],
                  "sample_rate_hz": 44100,
                  "buckets": [160],
                  "tokens_file": "unicode_indexer.json"
                }
                """.utf8
            ).write(to: emptyBundleDir.appendingPathComponent("manifest.json"))
        } catch {
            fail("Failed creating empty-mlmodelc fixture: \(error)")
        }
        assertThrows("Reject empty .mlmodelc directory", match: { (err: IosSpeechPackManifestError) in
            if case .missingReferencedFile = err { return true }
            return false
        }) {
            _ = try IosSpeechPackManifest.loadAndValidate(in: emptyBundleDir)
        }

        // 3b. Reject 0-byte regular model file (.tflite) and 0-byte tokens_file
        let zeroByteTokensDir = manifestsRoot.appendingPathComponent("zero-byte-tokens", isDirectory: true)
        do {
            try CoreMlFixtureHelper.createFakeCoreMlPackDirectory(at: zeroByteTokensDir)
            try Data().write(to: zeroByteTokensDir.appendingPathComponent("unicode_indexer.json"))
        } catch {
            fail("Failed creating zero-byte-tokens fixture: \(error)")
        }
        assertThrows("Reject 0-byte unicode_indexer.json", match: { (err: IosSpeechPackManifestError) in
            if case .missingReferencedFile(let path) = err { return path == "unicode_indexer.json" }
            return false
        }) {
            _ = try IosSpeechPackManifest.loadAndValidate(in: zeroByteTokensDir)
        }

        let zeroByteTfliteDir = manifestsRoot.appendingPathComponent("zero-byte-tflite", isDirectory: true)
        do {
            try fm.createDirectory(at: zeroByteTfliteDir.appendingPathComponent("litert", isDirectory: true), withIntermediateDirectories: true)
            try Data().write(to: zeroByteTfliteDir.appendingPathComponent("litert/text_encoder.tflite"))
            try Data(
                """
                {
                  "pack_id": "tts-supertonic3-multilang-v1",
                  "runtime": "litert",
                  "model_files": ["litert/text_encoder.tflite"],
                  "sample_rate_hz": 44100,
                  "buckets": [160]
                }
                """.utf8
            ).write(to: zeroByteTfliteDir.appendingPathComponent("manifest.json"))
        } catch {
            fail("Failed creating zero-byte-tflite fixture: \(error)")
        }
        assertThrows("Reject 0-byte .tflite file", match: { (err: IosSpeechPackManifestError) in
            if case .missingReferencedFile(let path) = err { return path == "litert/text_encoder.tflite" }
            return false
        }) {
            _ = try IosSpeechPackManifest.loadAndValidate(in: zeroByteTfliteDir)
        }

        // 3c. Reject symlink inside .mlmodelc bundle
        let symlinkBundleDir = manifestsRoot.appendingPathComponent("symlink-mlmodelc", isDirectory: true)
        do {
            let modelDir = symlinkBundleDir.appendingPathComponent("coreml/text_encoder.mlmodelc", isDirectory: true)
            try fm.createDirectory(at: modelDir, withIntermediateDirectories: true)
            try Data("[]".utf8).write(to: symlinkBundleDir.appendingPathComponent("unicode_indexer.json"))
            let targetOutside = manifestsRoot.appendingPathComponent("outside-secret.txt")
            try Data("secret".utf8).write(to: targetOutside)
            try fm.createSymbolicLink(
                at: modelDir.appendingPathComponent("model.mil"),
                withDestinationURL: targetOutside
            )
            try Data(
                """
                {
                  "pack_id": "tts-supertonic3-multilang-v1",
                  "runtime": "coreml",
                  "model_files": ["coreml/text_encoder.mlmodelc"],
                  "sample_rate_hz": 44100,
                  "buckets": [160],
                  "tokens_file": "unicode_indexer.json"
                }
                """.utf8
            ).write(to: symlinkBundleDir.appendingPathComponent("manifest.json"))
        } catch {
            fail("Failed creating symlink-mlmodelc fixture: \(error)")
        }
        assertThrows("Reject symlink inside .mlmodelc bundle", match: { (err: IosSpeechPackManifestError) in
            if case .unsafeRelativePath = err { return true }
            return false
        }) {
            _ = try IosSpeechPackManifest.loadAndValidate(in: symlinkBundleDir)
        }

        // 4. Reject invalid JSON contracts fail-closed
        let invalidPayloads: [String] = [
            "",
            #"{"packId":"tts-supertonic3-multilang-v1","runtime":"litert","modelFiles":["a.tflite"],"sampleRateHz":44100}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["../escape.tflite"],"sample_rate_hz":44100,"buckets":[160]}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a\\b.tflite"],"sample_rate_hz":44100,"buckets":[160]}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"tokens_file":".wordway-verified-sha256","sample_rate_hz":44100,"buckets":[160]}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["model.onnx"],"sample_rate_hz":44100,"buckets":[160]}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"coreml","model_files":["model.tflite"],"sample_rate_hz":44100,"buckets":[160]}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"onnx","model_files":["model.onnx"],"sample_rate_hz":44100,"buckets":[160]}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"buckets":[64,32],"sample_rate_hz":44100}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"buckets":[],"sample_rate_hz":44100}"#,
            #"{"pack_id":"tts-supertonic3-multilang-v1","runtime":"litert","model_files":["a.tflite"],"buckets":[160],"sample_rate_hz":4000}"#,
            #"{"pack_id":"wrong-pack","runtime":"litert","model_files":["a.tflite"],"buckets":[160],"sample_rate_hz":44100}"#,
        ]
        for payload in invalidPayloads {
            assertThrows("Reject invalid manifest payload: \(payload)", match: { (_: IosSpeechPackManifestError) in true }) {
                _ = try IosSpeechPackManifest.parseJson(payload, expectedPackId: ttsSupertonic3PackId)
            }
        }
    }

    private static func verifySessionRegistryAndObsoleteCleanup(in root: URL) {
        let fm = FileManager.default
        let packDir = root.appendingPathComponent("registry/\(ttsSupertonic3PackId)", isDirectory: true)
        do {
            try CoreMlFixtureHelper.createFakeCoreMlPackDirectory(at: packDir)
        } catch {
            fail("Failed creating session registry fixture: \(error)")
        }

        let evictedRecorder = LockedRecorder()
        let registry = IosSpeechPackSessionRegistry { packId in
            evictedRecorder.record(packId)
        }
        assertEqual(registry.activePackIds, Set<String>(), "Registry starts empty")
        assertEqual(registry.evictionCount, 0, "evictionCount starts at 0")

        do {
            let loaded = try registry.loadPack(packId: ttsSupertonic3PackId, directoryPath: packDir.path)
            assertEqual(loaded.packId, ttsSupertonic3PackId, "loadPack returns loaded CoreML pack")
            assertEqual(registry.activePackIds, Set([ttsSupertonic3PackId]), "Registry tracks active pack")
            assertTrue(registry.loadedPack(for: ttsSupertonic3PackId) != nil, "loadedPack returns pack")
        } catch {
            fail("Registry loadPack failed unexpectedly: \(error)")
        }

        assertThrows("loadPack rejects missing directory", match: { (err: IosSpeechPackManifestError) in
            if case .directoryMissing = err { return true }
            return false
        }) {
            _ = try registry.loadPack(packId: ttsSupertonic3PackId, directoryPath: root.appendingPathComponent("missing").path)
        }
        assertEqual(registry.activePackIds.count, 1, "Failed loadPack keeps existing activePackIds")

        registry.evictAllSessions()
        assertEqual(registry.activePackIds, Set<String>(), "evictAllSessions empties activePackIds")
        assertEqual(registry.evictionCount, 1, "evictAllSessions increments evictionCount")
        assertEqual(evictedRecorder.snapshot, [ttsSupertonic3PackId], "evictAllSessions notifies callback")
        assertNil(registry.loadedPack(for: ttsSupertonic3PackId), "loadedPack nil after eviction")

        // Verify deleteObsoletePackFiles removes legacy Zipformer/Whisper/part/extracting artifacts
        // while keeping active CoreML/Gemma packs and outside files strictly untouched.
        let storageDir = root.appendingPathComponent("model_packs", isDirectory: true)
        let outsideFile = root.appendingPathComponent("keep-outside.txt")
        do {
            try fm.createDirectory(at: storageDir.appendingPathComponent("asr-zipformer-vi-30m-v1", isDirectory: true), withIntermediateDirectories: true)
            try Data("zipformer".utf8).write(to: storageDir.appendingPathComponent("asr-zipformer-vi-30m-v1/encoder.onnx"))
            try Data("part".utf8).write(to: storageDir.appendingPathComponent("asr-zipformer-vi-30m-v1.part"))
            try fm.createDirectory(at: storageDir.appendingPathComponent("asr-whisper-base-multilang-v1.staging", isDirectory: true), withIntermediateDirectories: true)
            try Data("whisper".utf8).write(to: storageDir.appendingPathComponent("asr-whisper-base-multilang-v1.zip"))
            try Data("core".utf8).write(to: storageDir.appendingPathComponent("core-offline-v1.litertlm"))
            try Data("outside".utf8).write(to: outsideFile)
        } catch {
            fail("Failed creating obsolete cleanup fixtures: \(error)")
        }

        IosSpeechPackStorageCleanup.deleteObsoletePackFiles(localFileName: "asr-zipformer-vi-30m-v1", in: storageDir)
        IosSpeechPackStorageCleanup.deleteObsoletePackFiles(localFileName: "asr-whisper-base-multilang-v1", in: storageDir)
        IosSpeechPackStorageCleanup.deleteObsoletePackFiles(localFileName: "../keep-outside.txt", in: storageDir)

        assertFalse(fm.fileExists(atPath: storageDir.appendingPathComponent("asr-zipformer-vi-30m-v1").path), "Obsolete zipformer dir deleted")
        assertFalse(fm.fileExists(atPath: storageDir.appendingPathComponent("asr-zipformer-vi-30m-v1.part").path), "Obsolete .part deleted")
        assertFalse(fm.fileExists(atPath: storageDir.appendingPathComponent("asr-whisper-base-multilang-v1.staging").path), "Obsolete .staging deleted")
        assertFalse(fm.fileExists(atPath: storageDir.appendingPathComponent("asr-whisper-base-multilang-v1.zip").path), "Obsolete .zip deleted")
        assertTrue(fm.fileExists(atPath: storageDir.appendingPathComponent("core-offline-v1.litertlm").path), "Active core pack preserved")
        assertTrue(fm.fileExists(atPath: outsideFile.path), "Traversal input never touches outside files")
    }

    private static func verifySupertonic3TextNormalizerAndBucketChunker() {
        do {
            let processed = try Supertonic3TextProcessor.preprocessText(
                "  Xin chào — test@wordway, e.g., tốt ❤️ ",
                langTag: "vi"
            )
            assertTrue(processed.hasPrefix("<vi>") && processed.hasSuffix("</vi>"), "Language tag wrapper")
            assertTrue(processed.contains(" - ") && processed.contains(" at "), "Symbol and @ expansion")
            assertTrue(processed.contains("for example, "), "e.g., expansion")
            assertFalse(processed.contains("❤️"), "Emoji stripped")
            assertTrue(processed.hasSuffix(".</vi>"), "Terminal punctuation appended")

            assertThrows("Reject unsupported zh language", match: { (err: Supertonic3Error) in
                if case .unsupportedLanguage = err { return true }
                return false
            }) {
                _ = try Supertonic3TextProcessor.preprocessText("你好", langTag: "zh")
            }

            // Safe chunk limits: 140 Latin, 80 CJK
            let longLatin = (0..<12).map { "word\($0) sample sentence segment" }.joined(separator: ", ")
            let latinChunks = Supertonic3TextProcessor.chunkText(longLatin, langTag: "en")
            assertTrue(latinChunks.count >= 2, "Long Latin text splits into multiple chunks")
            for chunk in latinChunks {
                assertTrue(chunk.count <= 140, "Latin chunk length <= 140 (\(chunk.count))")
            }

            let longJa = String(repeating: "こんにちは、", count: 25)
            let jaChunks = Supertonic3TextProcessor.chunkText(longJa, langTag: "ja")
            assertTrue(jaChunks.count >= 2, "Long Japanese text splits into multiple chunks")
            for chunk in jaChunks {
                assertTrue(chunk.count <= 80, "JA chunk length <= 80 (\(chunk.count))")
            }

            // NFKD diacritic expansion guard: Vietnamese words with dense diacritics (< 140 chars in NFC
            // can exceed 160 NFKD scalars); splitChunksToFitBucket must split at word boundaries <= 160 tokens.
            let indexer = try Supertonic3TextProcessor.parseUnicodeIndexer(CoreMlFixtureHelper.buildSampleIndexerData())
            let denseViSentence = Array(repeating: "tiếng việt tuyệt vời", count: 6).joined(separator: " ")
            assertTrue(denseViSentence.count <= 140, "Raw NFC string is <= 140 chars")
            let fittedChunks = try Supertonic3TextProcessor.splitChunksToFitBucket(
                rawText: denseViSentence,
                langTag: "vi",
                indexer: indexer,
                maxTokens: 160
            )
            assertTrue(fittedChunks.count >= 2, "Dense NFKD Vietnamese text splits to fit bucket 160")
            for piece in fittedChunks {
                let encoded = try Supertonic3TextProcessor.encodeTextToBucket(
                    rawChunk: piece,
                    langTag: "vi",
                    indexer: indexer,
                    bucketSize: 160
                )
                assertEqual(encoded.textIds.count, 160, "Encoded textIds padded to 160")
                assertEqual(encoded.textMask.count, 160, "Encoded textMask padded to 160")
                assertTrue(encoded.validTokenCount <= 160 && encoded.validTokenCount > 0, "Valid token count <= 160")
                assertEqual(encoded.textMask[encoded.validTokenCount - 1], 1.0, "Active mask == 1.0")
                if encoded.validTokenCount < 160 {
                    assertEqual(encoded.textMask[encoded.validTokenCount], 0.0, "Padded mask == 0.0")
                    assertEqual(encoded.textIds[encoded.validTokenCount], 0, "Padded textId == 0")
                }
            }

            // Diffusion step counts: 4 for short <= 25 chars, 3 for > 25 chars
            assertEqual(Supertonic3TextProcessor.resolveDiffusionSteps(for: "hello"), 4, "Short term uses 4 diffusion steps")
            assertEqual(Supertonic3TextProcessor.resolveDiffusionSteps(for: String(repeating: "a", count: 25)), 4, "25 chars uses 4 diffusion steps")
            assertEqual(Supertonic3TextProcessor.resolveDiffusionSteps(for: String(repeating: "a", count: 26)), 3, "26 chars uses 3 diffusion steps")
        } catch {
            fail("Supertonic 3 text processor checks failed unexpectedly: \(error)")
        }
    }

    private static func verifyFloat16StridedMultiArrayAndLatentMath() {
        // 1. Portable IEEE-754 Float16 decoding
        assertAlmostEqual(CoreMlMultiArraySupport.decodeFloat16Portable(bitPattern: 0x3C00), 1.0, "Float16 1.0")
        assertAlmostEqual(CoreMlMultiArraySupport.decodeFloat16Portable(bitPattern: 0xC100), -2.5, "Float16 -2.5")
        assertAlmostEqual(CoreMlMultiArraySupport.decodeFloat16Portable(bitPattern: 0x0000), 0.0, "Float16 0.0")
        assertTrue(CoreMlMultiArraySupport.decodeFloat16Portable(bitPattern: 0x7E00).isNaN, "Float16 NaN")

        // 2. Real MLMultiArray with .float16 AND padded ANE row strides ([1, 2, 4] with strides [32, 8, 1])
        let d0 = 1, d1 = 2, d2 = 4
        let s1 = 8, s0 = d1 * s1
        var rawBuffer = [UInt16](repeating: 0xFFFF, count: s0 * 2) // sentinel padding bytes
        let expectedValues: [Float] = [
            0.5, -1.25, 2.0, 0.25,
            3.5, -0.75, 4.0, 1.5,
        ]
        #if arch(arm64)
        for r in 0..<d1 {
            for c in 0..<d2 {
                rawBuffer[r * s1 + c] = Float16(expectedValues[r * d2 + c]).bitPattern
            }
        }
        #else
        // Hand-encoded binary16 patterns matching expectedValues
        let bitPatterns: [UInt16] = [
            0x3800, 0xBD00, 0x4000, 0x3400,
            0x4300, 0xBA00, 0x4400, 0x3E00,
        ]
        for r in 0..<d1 {
            for c in 0..<d2 {
                rawBuffer[r * s1 + c] = bitPatterns[r * d2 + c]
            }
        }
        #endif

        do {
            try rawBuffer.withUnsafeMutableBytes { buf in
                let arr = try MLMultiArray(
                    dataPointer: buf.baseAddress!,
                    shape: [NSNumber(value: d0), NSNumber(value: d1), NSNumber(value: d2)],
                    dataType: .float16,
                    strides: [NSNumber(value: s0), NSNumber(value: s1), 1],
                    deallocator: nil
                )
                let decoded = try CoreMlMultiArraySupport.readFloatArray(
                    arr,
                    tensorName: "test_padded_fp16",
                    expectedShape: [1, 2, 4]
                )
                assertEqual(decoded.count, 8, "Decoded strided Float16 element count")
                for idx in expectedValues.indices {
                    assertAlmostEqual(decoded[idx], expectedValues[idx], "Strided Float16[\(idx)]")
                }

                // Partial slice in last dimension (like vocoder wav_tts [1, 491520] -> wavSamples)
                let sliced = try CoreMlMultiArraySupport.readFloatArray(
                    arr,
                    tensorName: "test_padded_slice",
                    expectedShape: [1, 2, 4],
                    maxLastDimCount: 2
                )
                assertEqual(sliced.count, 4, "Sliced strided Float16 count")
                assertAlmostEqual(sliced[0], 0.5, "Sliced[0]")
                assertAlmostEqual(sliced[1], -1.25, "Sliced[1]")
                assertAlmostEqual(sliced[2], 3.5, "Sliced[2]")
                assertAlmostEqual(sliced[3], -0.75, "Sliced[3]")
            }

            // 3. Int32 & Float32 MLMultiArray construction
            let int32Arr = try CoreMlMultiArraySupport.makeInt32Array(
                shape: [1, 160],
                values: (0..<160).map { Int32($0) },
                tensorName: "text_ids"
            )
            assertEqual(int32Arr.dataType, .int32, "text_ids MLMultiArray dataType == .int32")
            assertEqual(int32Arr.shape.map { $0.intValue }, [1, 160], "text_ids shape == [1, 160]")

            // 4. Last-frame edge replication across all 144 channels
            let channels = 144
            let bucket = 160
            let validFrames = 12
            var rawLatent = [Float](repeating: -99.0, count: channels * bucket)
            for c in 0..<channels {
                for t in 0..<validFrames {
                    rawLatent[c * bucket + t] = Float(c) * 0.1 + Float(t) * 0.01
                }
            }
            let replicated = Supertonic3PipelineMath.replicateTailEdgeFrame(
                latent: rawLatent,
                channels: channels,
                bucketSize: bucket,
                validFrameCount: validFrames
            )
            for c in 0..<channels {
                let expectedEdge = rawLatent[c * bucket + (validFrames - 1)]
                assertAlmostEqual(replicated[c * bucket + 0], Float(c) * 0.1, "Active frame 0 preserved")
                for t in validFrames..<bucket {
                    assertAlmostEqual(replicated[c * bucket + t], expectedEdge, "Channel \(c) frame \(t) matches edge frame \(validFrames - 1)")
                }
            }

            // 5. Wav sample clamping to maxBucketSamples (160 * 3072 = 491520)
            let cfg = try Supertonic3Config.parseJson(CoreMlFixtureHelper.buildSampleTtsConfigData())
            assertEqual(cfg.chunkSize, 3072, "Config chunkSize == 3072")
            assertEqual(cfg.effectiveLatentDim, 144, "Config effectiveLatentDim == 144")
            let clamped = Supertonic3PipelineMath.sampleNoisyLatent(durationSec: 20.0, config: cfg)
            assertEqual(clamped.wavSampleCount, 491_520, "wavSampleCount capped at 491,520")
            assertEqual(clamped.validFrameCount, 160, "validFrameCount capped at 160")
        } catch {
            fail("Float16 stride / latent math verification failed: \(error)")
        }
    }

    private static func verifyCoreMlPipelineStepsCacheAndFallback(in root: URL) {
        let packDir = root.appendingPathComponent("runner-pack", isDirectory: true)
        do {
            try CoreMlFixtureHelper.createFakeCoreMlPackDirectory(at: packDir)
        } catch {
            fail("Failed creating runner fixture pack: \(error)")
        }

        let mockExecutor = MockSupertonic3Executor()
        let pipeline = Supertonic3CoreMlTtsPipeline(
            executorFactory: { _, _, _, _ in mockExecutor }
        )
        let registry = IosSpeechPackSessionRegistry()
        let audioOut = RecordingFloatAudioOutput()
        let runner = IosCoreMlSupertonic3TtsRunner(
            sessionRegistry: registry,
            pipeline: pipeline,
            audioOutput: audioOut
        )

        func speakSync(text: String, lang: String, voiceId: String? = "F1") -> String? {
            let sem = DispatchSemaphore(value: 0)
            var capturedErr: String? = nil
            runner.speak(
                packId: ttsSupertonic3PackId,
                directoryPath: packDir.path,
                text: text,
                languageTag: lang,
                speechRate: 1.0,
                voiceId: voiceId
            ) { err in
                capturedErr = err
                sem.signal()
            }
            let waitRes = sem.wait(timeout: .now() + .seconds(5))
            assertEqual(waitRes, .success, "speakSync completed within timeout")
            return capturedErr
        }

        // 1. Short word (<= 25 chars) -> 4 diffusion steps + edge replication + audio playback + cache populate
        let err1 = speakSync(text: "apple", lang: "en")
        assertNil(err1, "Short word CoreML synthesis succeeds")
        assertEqual(mockExecutor.durationCallCount, 1, "Short word calls duration_predictor once")
        assertEqual(mockExecutor.textEncoderCallCount, 1, "Short word calls text_encoder once")
        assertEqual(mockExecutor.vectorStepHistory.count, 4, "Short word runs 4 diffusion steps")
        assertEqual(mockExecutor.vectorStepHistory.map { $0.totalStep }, [4, 4, 4, 4], "totalStep == 4")
        assertEqual(mockExecutor.vectorStepHistory.map { $0.currentStep }, [0, 1, 2, 3], "currentStep == 0..3")
        assertEqual(audioOut.playedCalls.count, 1, "Audio player invoked once")
        assertEqual(audioOut.playedCalls[0].sampleRateHz, 44_100, "Audio output sampleRateHz == 44100")
        assertEqual(runner.cachedPcmEntryCount, 1, "PCM LRU cache stores short word")

        // Verify vocoder received edge-replicated tail frames
        let vocoderLatent = assertNotNil(mockExecutor.vocoderInputs.first, "vocoder input recorded")
        let expectedSamples = Int(0.8 * 44_100)
        let expectedValidFrames = (expectedSamples + 3071) / 3072
        assertEqual(mockExecutor.vocoderWavSampleCounts.first, expectedSamples, "vocoder wavSampleCount matches 0.8 * 44100")
        let ch5Edge = vocoderLatent[5 * 160 + (expectedValidFrames - 1)]
        assertAlmostEqual(
            vocoderLatent[5 * 160 + 159],
            ch5Edge,
            "Vocoder tail frame 159 replicates last valid frame"
        )

        // 2. Cache hit replays without re-running CoreML inference
        let err2 = speakSync(text: "apple", lang: "en")
        assertNil(err2, "Cached replay succeeds")
        assertEqual(mockExecutor.durationCallCount, 1, "Cache hit skips CoreML duration_predictor")
        assertEqual(audioOut.playedCalls.count, 2, "Cache hit replays audio")

        // 3. Long sentence (> 25 chars) -> 3 diffusion steps
        mockExecutor.vectorStepHistory.removeAll()
        let err3 = speakSync(text: "This is a full sentence exceeding twenty five characters.", lang: "en", voiceId: "M1")
        assertNil(err3, "Long sentence CoreML synthesis succeeds")
        assertEqual(mockExecutor.vectorStepHistory.count, 3, "Long sentence runs 3 diffusion steps")
        assertEqual(mockExecutor.vectorStepHistory.map { $0.totalStep }, [3, 3, 3], "totalStep == 3")
        assertEqual(mockExecutor.vectorStepHistory.map { $0.currentStep }, [0, 1, 2], "currentStep == 0..2")
        assertEqual(runner.cachedPcmEntryCount, 2, "PCM LRU cache stores sentence")

        // 4. Chinese (zh) returns explicit error so KMP routes to AVSpeechSynthesizer
        let errZh = speakSync(text: "你好", lang: "zh")
        assertTrue(errZh != nil && errZh!.contains("zh"), "Chinese returns explicit fallback reason")

        // 5. Executor error propagates explicit reason (never silent swallow)
        mockExecutor.throwOnDurationError = Supertonic3Error.predictionFailed(model: "duration_predictor", detail: "Mock ANE fault")
        let errFail = speakSync(text: "fresh phrase", lang: "en")
        assertTrue(errFail != nil && errFail!.contains("Mock ANE fault"), "Executor error propagates cleanly")
        mockExecutor.throwOnDurationError = nil

        // 6. Eviction clears cache, sessions, and resets audio engine
        runner.evictSessions()
        assertEqual(runner.cachedPcmEntryCount, 0, "evictSessions clears PCM LRU cache")
        assertEqual(registry.activePackIds, Set<String>(), "evictSessions clears active sessions")
        assertTrue(audioOut.resetCount >= 1, "evictSessions resets audio engine")

        // 7. TtsPcmLruCache respects maxEntries and maxTotalBytes LRU eviction
        let lru = TtsPcmLruCache(maxEntries: 2, maxTotalBytes: 24)
        let k1 = TtsPcmCacheKey(packId: "p", languageTag: "en", voiceId: "F1", rateBucket: 100, normalizedText: "a")
        let k2 = TtsPcmCacheKey(packId: "p", languageTag: "en", voiceId: "F1", rateBucket: 100, normalizedText: "b")
        let k3 = TtsPcmCacheKey(packId: "p", languageTag: "en", voiceId: "F1", rateBucket: 100, normalizedText: "c")
        lru.put(k1, audio: CachedFloatPcmAudio(samples: [1, 2], sampleRateHz: 44_100)) // 8 bytes
        lru.put(k2, audio: CachedFloatPcmAudio(samples: [3, 4], sampleRateHz: 44_100)) // 8 bytes
        _ = lru.get(k1) // promote k1 as MRU, k2 becomes LRU
        lru.put(k3, audio: CachedFloatPcmAudio(samples: [5, 6], sampleRateHz: 44_100)) // evicts k2
        assertEqual(lru.entryCount, 2, "LRU cache keeps maxEntries == 2")
        assertTrue(lru.get(k1) != nil, "LRU retains recently accessed k1")
        assertNil(lru.get(k2), "LRU evicted least-recently-used k2")
        assertTrue(lru.get(k3) != nil, "LRU retains newly inserted k3")

        // 8. Latest-wins preemption completes superseded request cleanly with nil without deadlock
        let sem1 = DispatchSemaphore(value: 0)
        let sem2 = DispatchSemaphore(value: 0)
        var preemptedErr: String? = "sentinel"
        var winnerErr: String? = "sentinel"
        runner.speak(
            packId: ttsSupertonic3PackId,
            directoryPath: packDir.path,
            text: "first",
            languageTag: "en",
            speechRate: 1.0,
            voiceId: "F1"
        ) { err in
            preemptedErr = err
            sem1.signal()
        }
        runner.speak(
            packId: ttsSupertonic3PackId,
            directoryPath: packDir.path,
            text: "second",
            languageTag: "en",
            speechRate: 1.0,
            voiceId: "F1"
        ) { err in
            winnerErr = err
            sem2.signal()
        }
        assertEqual(sem1.wait(timeout: .now() + .seconds(5)), .success, "Preempted callback invoked once")
        assertEqual(sem2.wait(timeout: .now() + .seconds(5)), .success, "Latest winner callback invoked once")
        assertNil(preemptedErr, "Preempted call resolves cleanly with nil")
        assertNil(winnerErr, "Latest winner resolves cleanly with nil")
    }
}
