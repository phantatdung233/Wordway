import Compression
import Foundation
import os

private let speechRuntimeLogger = Logger(subsystem: "com.wordway.app", category: "SpeechPackRuntime")

/// Pure-Swift, zero-SPM ZIP archive extractor, runtime-agnostic speech pack manifest validator
/// (`litert` `.tflite` & `coreml` `.mlmodelc`), obsolete pack cleaner, and session lifecycle registry
/// for Wordway iOS (ADR-0010, ADR-0016).
///
/// Kept strictly free of UIKit, SwiftUI, AVFoundation, CoreML, Speech, and WordwayShared imports
/// so macOS CI can run `swiftc -typecheck` plus standalone runtime tests in `scripts/verify-ios-speech.swift`.

enum IosZipArchiveError: Error, Equatable, LocalizedError, Sendable {
    case emptyArchive
    case invalidArchive(String)
    case unsupportedFormat(String)
    case unsafeEntryPath(String)
    case decompressionFailed(String)
    case checksumMismatch(String)
    case quotaExceeded(String)
    case invalidVerifiedDigest

    var errorDescription: String? {
        switch self {
        case .emptyArchive:
            return "Tệp nén gói mô hình trống."
        case .invalidArchive(let detail):
            return "Tệp nén gói mô hình không hợp lệ: \(detail)"
        case .unsupportedFormat(let detail):
            return "Định dạng tệp nén không được hỗ trợ: \(detail)"
        case .unsafeEntryPath(let path):
            return "Đường dẫn tệp nén không an toàn bị từ chối: \(path)"
        case .decompressionFailed(let detail):
            return "Giải nén tệp gói mô hình thất bại: \(detail)"
        case .checksumMismatch(let entry):
            return "Sai mã kiểm tra CRC-32 khi giải nén tệp: \(entry)"
        case .quotaExceeded(let detail):
            return "Tệp nén vượt quá giới hạn an toàn: \(detail)"
        case .invalidVerifiedDigest:
            return "Thiếu mã SHA-256 hợp lệ để đánh dấu thư mục đã xác minh."
        }
    }
}

enum IosZipArchiveExtractor {
    static let verifiedMarkerFileName = ".wordway-verified-sha256"
    static let stagingSuffix = ".extracting"
    static let defaultMaxExtractedBytes: Int = 2 * 1024 * 1024 * 1024
    static let minUncompressedLimitBytes: Int = 64 * 1024 * 1024
    static let defaultMaxEntryCount: Int = 512

    static func maxUncompressedBytes(
        declaredExtractedBytes: Int64?,
        archiveSizeBytes: Int64
    ) -> Int {
        let base = max(Int64(0), declaredExtractedBytes ?? archiveSizeBytes)
        let doubled = base > Int64.max / 2 ? Int64.max : base * 2
        let withFloor = max(doubled, Int64(minUncompressedLimitBytes))
        return Int(min(withFloor, Int64(defaultMaxExtractedBytes)))
    }

    private static let localHeaderSignature: UInt32 = 0x0403_4B50
    private static let centralHeaderSignature: UInt32 = 0x0201_4B50
    private static let eocdSignature: UInt32 = 0x0605_4B50
    private static let minEocdLength: Int = 22
    private static let maxZipCommentLength: Int = 65_535
    private static let methodStored: UInt16 = 0
    private static let methodDeflate: UInt16 = 8
    private static let unixFileTypeMask: UInt32 = 0o170_000
    private static let unixSymlinkType: UInt32 = 0o120_000
    private static let deflateChunkBytes: Int = 64 * 1024

    private struct CentralDirectoryEntry {
        let relativePath: String
        let isDirectory: Bool
        let compressionMethod: UInt16
        let crc32: UInt32
        let compressedSize: Int
        let uncompressedSize: Int
        let localHeaderOffset: Int
    }

    @discardableResult
    static func extractArchiveAtomically(
        archiveUrl: URL,
        destinationDir: URL,
        verifiedSha256: String,
        maxExtractedBytes: Int = defaultMaxExtractedBytes,
        maxEntryCount: Int = defaultMaxEntryCount
    ) throws -> String {
        let normalizedSha256 = verifiedSha256
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        guard !normalizedSha256.isEmpty else {
            throw IosZipArchiveError.invalidVerifiedDigest
        }

        let fileManager = FileManager.default
        let archiveData: Data
        do {
            archiveData = try Data(contentsOf: archiveUrl, options: [.mappedIfSafe])
        } catch {
            throw IosZipArchiveError.invalidArchive("Không thể đọc tệp lưu trữ: \(error.localizedDescription)")
        }
        guard !archiveData.isEmpty else {
            throw IosZipArchiveError.emptyArchive
        }

        let parentDir = destinationDir.deletingLastPathComponent()
        let stagingDir = parentDir.appendingPathComponent(
            "\(destinationDir.lastPathComponent)\(stagingSuffix)",
            isDirectory: true
        )

        try fileManager.createDirectory(at: parentDir, withIntermediateDirectories: true)
        if fileManager.fileExists(atPath: stagingDir.path) {
            try fileManager.removeItem(at: stagingDir)
        }
        try fileManager.createDirectory(at: stagingDir, withIntermediateDirectories: true)

        do {
            try excludeFromBackup(stagingDir)
            let entries = try parseCentralDirectory(
                archiveData: archiveData,
                maxEntryCount: maxEntryCount
            )

            let canonicalStagingDir = stagingDir
                .resolvingSymlinksInPath()
                .standardizedFileURL
            let canonicalStagingPath = canonicalStagingDir.path
            let canonicalStagingPrefix = canonicalStagingPath.hasSuffix("/")
                ? canonicalStagingPath
                : canonicalStagingPath + "/"

            var totalExtractedBytes = 0
            var extractedFileCount = 0

            for entry in entries {
                let safePath = try validateRelativeEntryPath(entry.relativePath)
                let targetUrl = canonicalStagingDir
                    .appendingPathComponent(safePath, isDirectory: entry.isDirectory)
                    .standardizedFileURL
                try assertWithinCanonicalRoot(
                    targetUrl: targetUrl,
                    canonicalRootPath: canonicalStagingPath,
                    canonicalRootPrefix: canonicalStagingPrefix,
                    rawEntryPath: entry.relativePath
                )

                if entry.isDirectory {
                    try fileManager.createDirectory(at: targetUrl, withIntermediateDirectories: true)
                    let resolvedDir = targetUrl.resolvingSymlinksInPath().standardizedFileURL
                    try assertWithinCanonicalRoot(
                        targetUrl: resolvedDir,
                        canonicalRootPath: canonicalStagingPath,
                        canonicalRootPrefix: canonicalStagingPrefix,
                        rawEntryPath: entry.relativePath
                    )
                    continue
                }

                let (nextTotal, overflow) = totalExtractedBytes.addingReportingOverflow(entry.uncompressedSize)
                guard !overflow, nextTotal <= maxExtractedBytes else {
                    throw IosZipArchiveError.quotaExceeded("Dung lượng giải nén vượt giới hạn cho phép.")
                }

                let payloadRange = try locateEntryPayloadRange(
                    archiveData: archiveData,
                    entry: entry
                )

                let entryParent = targetUrl.deletingLastPathComponent()
                try fileManager.createDirectory(at: entryParent, withIntermediateDirectories: true)
                let resolvedParent = entryParent.resolvingSymlinksInPath().standardizedFileURL
                try assertWithinCanonicalRoot(
                    targetUrl: resolvedParent,
                    canonicalRootPath: canonicalStagingPath,
                    canonicalRootPrefix: canonicalStagingPrefix,
                    rawEntryPath: entry.relativePath
                )

                let writtenBytes = try extractEntryToFile(
                    archiveData: archiveData,
                    payloadRange: payloadRange,
                    entry: entry,
                    targetUrl: targetUrl,
                    maxRemainingArchiveBytes: maxExtractedBytes - totalExtractedBytes
                )
                totalExtractedBytes += writtenBytes
                extractedFileCount += 1
            }

            guard extractedFileCount > 0 else {
                throw IosZipArchiveError.emptyArchive
            }

            let markerUrl = stagingDir.appendingPathComponent(verifiedMarkerFileName, isDirectory: false)
            guard let markerData = "\(normalizedSha256)\n".data(using: .utf8) else {
                throw IosZipArchiveError.invalidVerifiedDigest
            }
            try markerData.write(to: markerUrl, options: [.atomic])
            try excludeFromBackup(stagingDir)

            if fileManager.fileExists(atPath: destinationDir.path) {
                _ = try fileManager.replaceItemAt(
                    destinationDir,
                    withItemAt: stagingDir,
                    backupItemName: nil,
                    options: [.usingNewMetadataOnly]
                )
            } else {
                try fileManager.moveItem(at: stagingDir, to: destinationDir)
            }
            try excludeFromBackup(destinationDir)
            return destinationDir.path
        } catch {
            if fileManager.fileExists(atPath: stagingDir.path) {
                do {
                    try fileManager.removeItem(at: stagingDir)
                } catch let cleanupError {
                    speechRuntimeLogger.warning(
                        "Không thể dọn thư mục tạm \(stagingDir.lastPathComponent, privacy: .public): \(cleanupError.localizedDescription, privacy: .public)"
                    )
                }
            }
            throw error
        }
    }

    static func readVerifiedMarkerSha256(at directoryUrl: URL) -> String? {
        guard isDirectory(at: directoryUrl) else {
            return nil
        }
        let markerUrl = directoryUrl.appendingPathComponent(verifiedMarkerFileName, isDirectory: false)
        guard isRegularFile(at: markerUrl) else {
            return nil
        }
        do {
            let raw = try String(contentsOf: markerUrl, encoding: .utf8)
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            return trimmed.isEmpty ? nil : trimmed
        } catch {
            speechRuntimeLogger.warning(
                "Không thể đọc tệp xác minh SHA-256 tại \(directoryUrl.lastPathComponent, privacy: .public): \(error.localizedDescription, privacy: .public)"
            )
            return nil
        }
    }

    static func verifiedDirectoryPath(
        at directoryUrl: URL,
        expectedSha256: String
    ) -> String? {
        let normalizedExpected = expectedSha256
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        guard !normalizedExpected.isEmpty,
              let actualMarker = readVerifiedMarkerSha256(at: directoryUrl),
              actualMarker == normalizedExpected else {
            return nil
        }
        return directoryUrl.path
    }

    static func validateRelativeEntryPath(_ rawPath: String) throws -> String {
        guard !rawPath.isEmpty else {
            throw IosZipArchiveError.unsafeEntryPath(rawPath)
        }
        if rawPath.utf8.contains(0) {
            throw IosZipArchiveError.unsafeEntryPath(rawPath)
        }
        if rawPath.hasPrefix("/") || rawPath.hasPrefix("\\") || rawPath.contains("\\") {
            throw IosZipArchiveError.unsafeEntryPath(rawPath)
        }

        let trimmedTrailingSlashes = rawPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !trimmedTrailingSlashes.isEmpty else {
            throw IosZipArchiveError.unsafeEntryPath(rawPath)
        }

        let components = trimmedTrailingSlashes.split(separator: "/", omittingEmptySubsequences: false)
        for (index, segment) in components.enumerated() {
            if segment.isEmpty || segment == "." || segment == ".." {
                throw IosZipArchiveError.unsafeEntryPath(rawPath)
            }
            if index == 0 && segment.contains(":") {
                throw IosZipArchiveError.unsafeEntryPath(rawPath)
            }
        }

        if components.contains(where: { $0 == verifiedMarkerFileName }) {
            throw IosZipArchiveError.unsafeEntryPath(rawPath)
        }

        return components.map(String.init).joined(separator: "/")
    }

    private static func parseCentralDirectory(
        archiveData: Data,
        maxEntryCount: Int
    ) throws -> [CentralDirectoryEntry] {
        guard archiveData.count >= minEocdLength else {
            throw IosZipArchiveError.invalidArchive("Tệp nhỏ hơn tiêu đề EOCD tối thiểu.")
        }

        let eocdOffset = try locateEocdOffset(in: archiveData)
        let diskNumber = readUInt16LE(archiveData, at: eocdOffset + 4)
        let centralDirStartDisk = readUInt16LE(archiveData, at: eocdOffset + 6)
        let entriesOnDisk = readUInt16LE(archiveData, at: eocdOffset + 8)
        let totalEntries = readUInt16LE(archiveData, at: eocdOffset + 10)
        let centralDirSize = readUInt32LE(archiveData, at: eocdOffset + 12)
        let centralDirOffset = readUInt32LE(archiveData, at: eocdOffset + 16)

        guard diskNumber == 0, centralDirStartDisk == 0, entriesOnDisk == totalEntries else {
            throw IosZipArchiveError.unsupportedFormat("Không hỗ trợ tệp ZIP chia nhiều đĩa.")
        }
        guard totalEntries != UInt16.max,
              centralDirSize != UInt32.max,
              centralDirOffset != UInt32.max else {
            throw IosZipArchiveError.unsupportedFormat("Không hỗ trợ tiêu đề ZIP64.")
        }
        guard totalEntries > 0 else {
            throw IosZipArchiveError.emptyArchive
        }
        let entryCount = Int(totalEntries)
        guard entryCount <= maxEntryCount else {
            throw IosZipArchiveError.quotaExceeded("Số lượng tệp trong kho lưu trữ vượt giới hạn.")
        }

        let cdStart = Int(centralDirOffset)
        let cdSize = Int(centralDirSize)
        let (cdEnd, cdOverflow) = cdStart.addingReportingOverflow(cdSize)
        guard !cdOverflow, cdStart >= 0, cdEnd <= eocdOffset else {
            throw IosZipArchiveError.invalidArchive("Vùng Central Directory vượt phạm vi tệp.")
        }

        var entries: [CentralDirectoryEntry] = []
        entries.reserveCapacity(entryCount)
        var cursor = cdStart

        for _ in 0..<entryCount {
            guard cursor + 46 <= cdEnd else {
                throw IosZipArchiveError.invalidArchive("Tiêu đề Central Directory bị cắt cụt.")
            }
            let signature = readUInt32LE(archiveData, at: cursor)
            guard signature == centralHeaderSignature else {
                throw IosZipArchiveError.invalidArchive("Chữ ký Central Directory không hợp lệ.")
            }

            let generalPurposeFlag = readUInt16LE(archiveData, at: cursor + 8)
            if (generalPurposeFlag & 0x0001) != 0 {
                throw IosZipArchiveError.unsupportedFormat("Không hỗ trợ tệp ZIP có mã hóa.")
            }

            let compressionMethod = readUInt16LE(archiveData, at: cursor + 10)
            guard compressionMethod == methodStored || compressionMethod == methodDeflate else {
                throw IosZipArchiveError.unsupportedFormat(
                    "Phương thức nén không hỗ trợ (\(compressionMethod))."
                )
            }

            let crc32 = readUInt32LE(archiveData, at: cursor + 16)
            let compressedSizeU32 = readUInt32LE(archiveData, at: cursor + 20)
            let uncompressedSizeU32 = readUInt32LE(archiveData, at: cursor + 24)
            let fileNameLength = Int(readUInt16LE(archiveData, at: cursor + 28))
            let extraFieldLength = Int(readUInt16LE(archiveData, at: cursor + 30))
            let commentLength = Int(readUInt16LE(archiveData, at: cursor + 32))
            let externalAttributes = readUInt32LE(archiveData, at: cursor + 38)
            let localHeaderOffsetU32 = readUInt32LE(archiveData, at: cursor + 42)

            guard compressedSizeU32 != UInt32.max,
                  uncompressedSizeU32 != UInt32.max,
                  localHeaderOffsetU32 != UInt32.max else {
                throw IosZipArchiveError.unsupportedFormat("Không hỗ trợ mục ZIP64.")
            }

            let unixType = (externalAttributes >> 16) & unixFileTypeMask
            if unixType == unixSymlinkType {
                throw IosZipArchiveError.unsafeEntryPath("symlink")
            }

            let nameStart = cursor + 46
            let nameEnd = nameStart + fileNameLength
            let nextCursor = nameEnd + extraFieldLength + commentLength
            guard nextCursor <= cdEnd else {
                throw IosZipArchiveError.invalidArchive("Tên tệp hoặc dữ liệu mở rộng vượt giới hạn.")
            }

            let nameData = archiveData.subdata(in: nameStart..<nameEnd)
            guard let entryPath = String(data: nameData, encoding: .utf8) else {
                throw IosZipArchiveError.invalidArchive("Tên tệp trong ZIP không phải UTF-8 hợp lệ.")
            }

            entries.append(
                CentralDirectoryEntry(
                    relativePath: entryPath,
                    isDirectory: entryPath.hasSuffix("/"),
                    compressionMethod: compressionMethod,
                    crc32: crc32,
                    compressedSize: Int(compressedSizeU32),
                    uncompressedSize: Int(uncompressedSizeU32),
                    localHeaderOffset: Int(localHeaderOffsetU32)
                )
            )
            cursor = nextCursor
        }

        return entries
    }

    private static func locateEocdOffset(in archiveData: Data) throws -> Int {
        let minOffset = max(0, archiveData.count - minEocdLength - maxZipCommentLength)
        let maxOffset = archiveData.count - minEocdLength
        var offset = maxOffset
        while offset >= minOffset {
            if readUInt32LE(archiveData, at: offset) == eocdSignature {
                let commentLength = Int(readUInt16LE(archiveData, at: offset + 20))
                if offset + minEocdLength + commentLength == archiveData.count {
                    return offset
                }
            }
            offset -= 1
        }
        throw IosZipArchiveError.invalidArchive("Không tìm thấy tiêu đề kết thúc Central Directory (EOCD).")
    }

    private static func locateEntryPayloadRange(
        archiveData: Data,
        entry: CentralDirectoryEntry
    ) throws -> Range<Int> {
        let localOffset = entry.localHeaderOffset
        guard localOffset >= 0, localOffset + 30 <= archiveData.count else {
            throw IosZipArchiveError.invalidArchive("Tiêu đề Local File Header bị cắt cụt.")
        }
        let signature = readUInt32LE(archiveData, at: localOffset)
        guard signature == localHeaderSignature else {
            throw IosZipArchiveError.invalidArchive("Chữ ký Local File Header không hợp lệ.")
        }
        let localNameLength = Int(readUInt16LE(archiveData, at: localOffset + 26))
        let localExtraLength = Int(readUInt16LE(archiveData, at: localOffset + 28))
        let dataStart = localOffset + 30 + localNameLength + localExtraLength
        let (dataEnd, overflow) = dataStart.addingReportingOverflow(entry.compressedSize)
        guard !overflow, dataStart >= 0, dataEnd <= archiveData.count else {
            throw IosZipArchiveError.invalidArchive("Dữ liệu tệp nén bị cắt cụt.")
        }
        return dataStart..<dataEnd
    }

    private static func extractEntryToFile(
        archiveData: Data,
        payloadRange: Range<Int>,
        entry: CentralDirectoryEntry,
        targetUrl: URL,
        maxRemainingArchiveBytes: Int
    ) throws -> Int {
        guard entry.uncompressedSize <= maxRemainingArchiveBytes else {
            throw IosZipArchiveError.quotaExceeded("Tệp giải nén vượt giới hạn bộ nhớ.")
        }
        let fileManager = FileManager.default
        if fileManager.fileExists(atPath: targetUrl.path) {
            try fileManager.removeItem(at: targetUrl)
        }
        guard fileManager.createFile(atPath: targetUrl.path, contents: nil) else {
            throw IosZipArchiveError.decompressionFailed("Không thể tạo tệp giải nén cho \(entry.relativePath).")
        }
        let fileHandle = try FileHandle(forWritingTo: targetUrl)
        var handleClosed = false
        defer {
            if !handleClosed {
                do {
                    try fileHandle.close()
                } catch let closeError {
                    speechRuntimeLogger.warning(
                        "Lỗi đóng FileHandle giải nén \(entry.relativePath, privacy: .public): \(closeError.localizedDescription, privacy: .public)"
                    )
                }
            }
        }

        let (writtenBytes, actualCrc): (Int, UInt32)
        switch entry.compressionMethod {
        case methodStored:
            (writtenBytes, actualCrc) = try streamStoredEntry(
                archiveData: archiveData,
                payloadRange: payloadRange,
                entry: entry,
                fileHandle: fileHandle,
                maxRemainingArchiveBytes: maxRemainingArchiveBytes
            )

        case methodDeflate:
            (writtenBytes, actualCrc) = try streamDeflateEntry(
                archiveData: archiveData,
                payloadRange: payloadRange,
                entry: entry,
                fileHandle: fileHandle,
                maxRemainingArchiveBytes: maxRemainingArchiveBytes
            )

        default:
            throw IosZipArchiveError.unsupportedFormat(
                "Phương thức nén không hỗ trợ (\(entry.compressionMethod))."
            )
        }

        try fileHandle.close()
        handleClosed = true

        guard writtenBytes == entry.uncompressedSize else {
            throw IosZipArchiveError.decompressionFailed(
                "Kích thước giải nén không khớp cho \(entry.relativePath)."
            )
        }
        guard actualCrc == entry.crc32 else {
            throw IosZipArchiveError.checksumMismatch(entry.relativePath)
        }
        return writtenBytes
    }

    private static func streamStoredEntry(
        archiveData: Data,
        payloadRange: Range<Int>,
        entry: CentralDirectoryEntry,
        fileHandle: FileHandle,
        maxRemainingArchiveBytes: Int
    ) throws -> (writtenBytes: Int, crc32: UInt32) {
        guard payloadRange.count == entry.uncompressedSize else {
            throw IosZipArchiveError.invalidArchive(
                "Kích thước mục Stored không khớp cho \(entry.relativePath)."
            )
        }
        guard payloadRange.count <= maxRemainingArchiveBytes else {
            throw IosZipArchiveError.quotaExceeded("Dung lượng giải nén vượt giới hạn cho phép.")
        }
        var runningCrc: UInt32 = 0xFFFF_FFFF
        var written = 0
        try archiveData.withUnsafeBytes { rawArchive in
            guard let basePtr = rawArchive.bindMemory(to: UInt8.self).baseAddress else {
                if payloadRange.isEmpty {
                    return
                }
                throw IosZipArchiveError.invalidArchive("Không thể đọc dữ liệu Stored cho \(entry.relativePath).")
            }
            var offset = payloadRange.lowerBound
            let end = payloadRange.upperBound
            while offset < end {
                let chunkLen = min(deflateChunkBytes, end - offset)
                let chunkPtr = basePtr.advanced(by: offset)
                runningCrc = updateCrc32(runningCrc, pointer: chunkPtr, count: chunkLen)
                let view = Data(
                    bytesNoCopy: UnsafeMutableRawPointer(mutating: chunkPtr),
                    count: chunkLen,
                    deallocator: .none
                )
                try fileHandle.write(contentsOf: view)
                written += chunkLen
                offset += chunkLen
            }
        }
        return (written, runningCrc ^ 0xFFFF_FFFF)
    }

    private static func streamDeflateEntry(
        archiveData: Data,
        payloadRange: Range<Int>,
        entry: CentralDirectoryEntry,
        fileHandle: FileHandle,
        maxRemainingArchiveBytes: Int
    ) throws -> (writtenBytes: Int, crc32: UInt32) {
        guard !payloadRange.isEmpty else {
            throw IosZipArchiveError.decompressionFailed("Luồng DEFLATE rỗng cho \(entry.relativePath).")
        }

        let streamPtr = UnsafeMutablePointer<compression_stream>.allocate(capacity: 1)
        defer { streamPtr.deallocate() }

        let initStatus = compression_stream_init(
            streamPtr,
            COMPRESSION_STREAM_DECODE,
            COMPRESSION_ZLIB
        )
        guard initStatus == COMPRESSION_STATUS_OK else {
            throw IosZipArchiveError.decompressionFailed("Không thể khởi tạo bộ giải nén DEFLATE.")
        }
        defer { compression_stream_destroy(streamPtr) }

        let dstBuffer = UnsafeMutablePointer<UInt8>.allocate(capacity: deflateChunkBytes)
        defer { dstBuffer.deallocate() }

        var written = 0
        var runningCrc: UInt32 = 0xFFFF_FFFF

        try archiveData.withUnsafeBytes { rawArchive in
            guard let basePtr = rawArchive.bindMemory(to: UInt8.self).baseAddress else {
                throw IosZipArchiveError.decompressionFailed(
                    "Không thể đọc bộ đệm nén cho \(entry.relativePath)."
                )
            }
            streamPtr.pointee.src_ptr = basePtr.advanced(by: payloadRange.lowerBound)
            streamPtr.pointee.src_size = payloadRange.count

            while true {
                streamPtr.pointee.dst_ptr = dstBuffer
                streamPtr.pointee.dst_size = deflateChunkBytes

                let status = compression_stream_process(
                    streamPtr,
                    Int32(COMPRESSION_STREAM_FINALIZE.rawValue)
                )
                let produced = deflateChunkBytes - streamPtr.pointee.dst_size
                if produced > 0 {
                    guard written + produced <= maxRemainingArchiveBytes else {
                        throw IosZipArchiveError.quotaExceeded(
                            "Dung lượng giải nén vượt giới hạn cho phép."
                        )
                    }
                    guard written + produced <= entry.uncompressedSize else {
                        throw IosZipArchiveError.decompressionFailed(
                            "Dữ liệu giải nén vượt kích thước khai báo cho \(entry.relativePath)."
                        )
                    }
                    runningCrc = updateCrc32(runningCrc, pointer: dstBuffer, count: produced)
                    let chunkView = Data(
                        bytesNoCopy: UnsafeMutableRawPointer(dstBuffer),
                        count: produced,
                        deallocator: .none
                    )
                    try fileHandle.write(contentsOf: chunkView)
                    written += produced
                }

                switch status {
                case COMPRESSION_STATUS_END:
                    return
                case COMPRESSION_STATUS_OK:
                    if produced == 0 && streamPtr.pointee.src_size == 0 {
                        throw IosZipArchiveError.decompressionFailed(
                            "Luồng DEFLATE bị cắt cụt cho \(entry.relativePath)."
                        )
                    }
                default:
                    throw IosZipArchiveError.decompressionFailed(
                        "Luồng DEFLATE bị hỏng cho \(entry.relativePath)."
                    )
                }
            }
        }

        return (written, runningCrc ^ 0xFFFF_FFFF)
    }

    private static func assertWithinCanonicalRoot(
        targetUrl: URL,
        canonicalRootPath: String,
        canonicalRootPrefix: String,
        rawEntryPath: String
    ) throws {
        let path = targetUrl.standardizedFileURL.path
        let resolvedPath = targetUrl.resolvingSymlinksInPath().standardizedFileURL.path
        let isContained =
            (path == canonicalRootPath || path.hasPrefix(canonicalRootPrefix))
            && (resolvedPath == canonicalRootPath || resolvedPath.hasPrefix(canonicalRootPrefix))
        guard isContained else {
            throw IosZipArchiveError.unsafeEntryPath(rawEntryPath)
        }
    }

    private static func excludeFromBackup(_ url: URL) throws {
        var mutableUrl = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try mutableUrl.setResourceValues(values)
    }

    private static func isDirectory(at url: URL) -> Bool {
        var isDir: ObjCBool = false
        return FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir) && isDir.boolValue
    }

    private static func isRegularFile(at url: URL) -> Bool {
        do {
            let attrs = try FileManager.default.attributesOfItem(atPath: url.path)
            guard let fileType = attrs[.type] as? FileAttributeType else {
                return false
            }
            return fileType == .typeRegular
        } catch {
            return false
        }
    }

    private static func readUInt16LE(_ data: Data, at offset: Int) -> UInt16 {
        let b0 = UInt16(data[offset])
        let b1 = UInt16(data[offset + 1]) << 8
        return b0 | b1
    }

    private static func readUInt32LE(_ data: Data, at offset: Int) -> UInt32 {
        let b0 = UInt32(data[offset])
        let b1 = UInt32(data[offset + 1]) << 8
        let b2 = UInt32(data[offset + 2]) << 16
        let b3 = UInt32(data[offset + 3]) << 24
        return b0 | b1 | b2 | b3
    }

    private static let crc32Table: [UInt32] = {
        (0..<256).map { index in
            var c = UInt32(index)
            for _ in 0..<8 {
                if (c & 1) != 0 {
                    c = 0xEDB8_8320 ^ (c >> 1)
                } else {
                    c >>= 1
                }
            }
            return c
        }
    }()

    private static func updateCrc32(
        _ initialCrc: UInt32,
        pointer: UnsafePointer<UInt8>,
        count: Int
    ) -> UInt32 {
        var crc = initialCrc
        for idx in 0..<count {
            let lookupIndex = Int((crc ^ UInt32(pointer[idx])) & 0xFF)
            crc = crc32Table[lookupIndex] ^ (crc >> 8)
        }
        return crc
    }
}

enum IosSpeechPackManifestError: Error, Equatable, LocalizedError, Sendable {
    case directoryMissing(String)
    case manifestMissing(String)
    case manifestMalformed(String)
    case packIdMismatch(expected: String, actual: String)
    case unsupportedRuntime(String)
    case invalidSampleRate(Int)
    case invalidBuckets(String)
    case emptyModelFiles
    case unsafeRelativePath(String)
    case missingReferencedFile(String)

    var errorDescription: String? {
        switch self {
        case .directoryMissing(let path):
            return "Thư mục gói giọng nói không tồn tại: \(path)"
        case .manifestMissing(let path):
            return "Thiếu tệp manifest.json trong gói giọng nói: \(path)"
        case .manifestMalformed(let detail):
            return "Tệp manifest.json không hợp lệ: \(detail)"
        case .packIdMismatch(let expected, let actual):
            return "Mã gói trong manifest (\(actual)) không khớp (\(expected))."
        case .unsupportedRuntime(let runtime):
            return "Runtime trong manifest không được hỗ trợ: \(runtime)"
        case .invalidSampleRate(let rate):
            return "Tần số lấy mẫu trong manifest không hợp lệ: \(rate)"
        case .invalidBuckets(let detail):
            return "Danh sách bucket trong manifest không hợp lệ: \(detail)"
        case .emptyModelFiles:
            return "Danh sách tệp mô hình trong manifest bị rỗng."
        case .unsafeRelativePath(let path):
            return "Đường dẫn trong manifest không an toàn: \(path)"
        case .missingReferencedFile(let path):
            return "Thiếu tệp hoặc gói mô hình được khai báo trong manifest: \(path)"
        }
    }
}

/// Decodes and validates canonical `snake_case` `manifest.json` inside an extracted speech
/// `ModelPack` directory (matching KMP `SpeechPackManifest`, ADR-0016).
struct IosSpeechPackManifest: Codable, Equatable, Sendable {
    static let manifestFileName = "manifest.json"
    static let runtimeLiteRt = "litert"
    static let runtimeCoreMl = "coreml"
    static let supportedRuntimes: Set<String> = [runtimeLiteRt, runtimeCoreMl]
    static let defaultBuckets: [Int] = [32, 64, 96, 160]
    static let minSampleRateHz = 8_000
    static let maxSampleRateHz = 48_000

    let packId: String
    let runtime: String
    let modelFiles: [String]
    let sampleRateHz: Int
    let buckets: [Int]
    let tokensFile: String?
    let entryModel: String?

    enum CodingKeys: String, CodingKey {
        case packId = "pack_id"
        case runtime
        case modelFiles = "model_files"
        case sampleRateHz = "sample_rate_hz"
        case buckets
        case tokensFile = "tokens_file"
        case entryModel = "entry_model"
    }

    init(
        packId: String,
        runtime: String = runtimeLiteRt,
        modelFiles: [String],
        sampleRateHz: Int,
        buckets: [Int] = defaultBuckets,
        tokensFile: String? = nil,
        entryModel: String? = nil
    ) {
        self.packId = packId
        self.runtime = runtime
        self.modelFiles = modelFiles
        self.sampleRateHz = sampleRateHz
        self.buckets = buckets
        self.tokensFile = tokensFile
        self.entryModel = entryModel
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.packId = try container.decode(String.self, forKey: .packId)
        if container.contains(.runtime) {
            if try container.decodeNil(forKey: .runtime) {
                throw DecodingError.valueNotFound(
                    String.self,
                    DecodingError.Context(
                        codingPath: container.codingPath + [CodingKeys.runtime],
                        debugDescription: "runtime must not be null"
                    )
                )
            }
            self.runtime = try container.decode(String.self, forKey: .runtime)
        } else {
            self.runtime = Self.runtimeLiteRt
        }
        self.modelFiles = try container.decode([String].self, forKey: .modelFiles)
        self.sampleRateHz = try container.decode(Int.self, forKey: .sampleRateHz)
        if container.contains(.buckets) {
            if try container.decodeNil(forKey: .buckets) {
                throw DecodingError.valueNotFound(
                    [Int].self,
                    DecodingError.Context(
                        codingPath: container.codingPath + [CodingKeys.buckets],
                        debugDescription: "buckets must not be null"
                    )
                )
            }
            self.buckets = try container.decode([Int].self, forKey: .buckets)
        } else {
            self.buckets = Self.defaultBuckets
        }
        self.tokensFile = try container.decodeIfPresent(String.self, forKey: .tokensFile)
        self.entryModel = try container.decodeIfPresent(String.self, forKey: .entryModel)
    }

    var orderedModelFiles: [String] {
        var seen = Set<String>()
        var ordered: [String] = []
        if let entryModel, seen.insert(entryModel).inserted {
            ordered.append(entryModel)
        }
        for file in modelFiles where seen.insert(file).inserted {
            ordered.append(file)
        }
        return ordered
    }

    static func requiredExtensionForRuntime(_ runtime: String) -> String? {
        switch runtime.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case runtimeLiteRt:
            return ".tflite"
        case runtimeCoreMl:
            return ".mlmodelc"
        default:
            return nil
        }
    }

    static func parseJson(
        _ rawJson: String,
        expectedPackId: String? = nil
    ) throws -> IosSpeechPackManifest {
        guard !rawJson.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let data = rawJson.data(using: .utf8) else {
            throw IosSpeechPackManifestError.manifestMalformed("JSON trống hoặc không phải UTF-8.")
        }
        return try parseJsonData(data, expectedPackId: expectedPackId)
    }

    static func parseJsonData(
        _ data: Data,
        expectedPackId: String? = nil
    ) throws -> IosSpeechPackManifest {
        let decoded: IosSpeechPackManifest
        do {
            decoded = try JSONDecoder().decode(IosSpeechPackManifest.self, from: data)
        } catch {
            throw IosSpeechPackManifestError.manifestMalformed(error.localizedDescription)
        }

        let normalizedPackId = decoded.packId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalizedPackId.isEmpty else {
            throw IosSpeechPackManifestError.manifestMalformed("pack_id rỗng.")
        }
        if let expectedPackId {
            let trimmedExpected = expectedPackId.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedExpected.isEmpty && normalizedPackId != trimmedExpected {
                throw IosSpeechPackManifestError.packIdMismatch(
                    expected: trimmedExpected,
                    actual: normalizedPackId
                )
            }
        }

        let normalizedRuntime = decoded.runtime.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard let requiredExt = requiredExtensionForRuntime(normalizedRuntime) else {
            throw IosSpeechPackManifestError.unsupportedRuntime(decoded.runtime)
        }

        guard (minSampleRateHz...maxSampleRateHz).contains(decoded.sampleRateHz) else {
            throw IosSpeechPackManifestError.invalidSampleRate(decoded.sampleRateHz)
        }

        guard !decoded.buckets.isEmpty else {
            throw IosSpeechPackManifestError.invalidBuckets("buckets rỗng.")
        }
        for idx in decoded.buckets.indices {
            if decoded.buckets[idx] <= 0 {
                throw IosSpeechPackManifestError.invalidBuckets("bucket phải > 0 (\(decoded.buckets[idx])).")
            }
            if idx > 0 && decoded.buckets[idx] <= decoded.buckets[idx - 1] {
                throw IosSpeechPackManifestError.invalidBuckets("buckets phải tăng dần nghiêm ngặt.")
            }
        }

        guard !decoded.modelFiles.isEmpty else {
            throw IosSpeechPackManifestError.emptyModelFiles
        }

        var seenModels = Set<String>()
        var normalizedModelFiles: [String] = []
        normalizedModelFiles.reserveCapacity(decoded.modelFiles.count)
        for rawRelative in decoded.modelFiles {
            let safePath = try normalizeRelativePath(rawRelative, requiredExtension: requiredExt)
            if seenModels.insert(safePath).inserted {
                normalizedModelFiles.append(safePath)
            }
        }

        let normalizedEntryModel: String?
        if let rawEntry = decoded.entryModel {
            normalizedEntryModel = try normalizeRelativePath(rawEntry, requiredExtension: requiredExt)
        } else {
            normalizedEntryModel = nil
        }

        let normalizedTokensFile: String?
        if let rawTokens = decoded.tokensFile {
            normalizedTokensFile = try normalizeRelativePath(rawTokens, requiredExtension: nil)
        } else {
            normalizedTokensFile = nil
        }

        return IosSpeechPackManifest(
            packId: normalizedPackId,
            runtime: normalizedRuntime,
            modelFiles: normalizedModelFiles,
            sampleRateHz: decoded.sampleRateHz,
            buckets: decoded.buckets,
            tokensFile: normalizedTokensFile,
            entryModel: normalizedEntryModel
        )
    }

    static func loadAndValidate(
        in directoryUrl: URL,
        expectedPackId: String? = nil
    ) throws -> IosSpeechPackManifest {
        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: directoryUrl.path, isDirectory: &isDir),
              isDir.boolValue else {
            throw IosSpeechPackManifestError.directoryMissing(directoryUrl.path)
        }

        let canonicalDir = directoryUrl.resolvingSymlinksInPath().standardizedFileURL
        let canonicalPrefix = canonicalDir.path.hasSuffix("/")
            ? canonicalDir.path
            : canonicalDir.path + "/"

        let manifestUrl = canonicalDir.appendingPathComponent(manifestFileName, isDirectory: false)
        guard FileManager.default.fileExists(atPath: manifestUrl.path) else {
            throw IosSpeechPackManifestError.manifestMissing(manifestUrl.path)
        }

        let manifestData: Data
        do {
            manifestData = try Data(contentsOf: manifestUrl)
        } catch {
            throw IosSpeechPackManifestError.manifestMalformed(error.localizedDescription)
        }

        let parsed = try parseJsonData(manifestData, expectedPackId: expectedPackId)
        let expectDirectoryBundles = (parsed.runtime == runtimeCoreMl)

        for modelRel in parsed.modelFiles {
            try validateExtractedTarget(
                relativePath: modelRel,
                expectDirectoryBundle: expectDirectoryBundles,
                canonicalDir: canonicalDir,
                canonicalPrefix: canonicalPrefix
            )
        }
        if let entryModel = parsed.entryModel {
            try validateExtractedTarget(
                relativePath: entryModel,
                expectDirectoryBundle: expectDirectoryBundles,
                canonicalDir: canonicalDir,
                canonicalPrefix: canonicalPrefix
            )
        }
        if let tokensFile = parsed.tokensFile {
            try validateExtractedTarget(
                relativePath: tokensFile,
                expectDirectoryBundle: false,
                canonicalDir: canonicalDir,
                canonicalPrefix: canonicalPrefix
            )
        }
        return parsed
    }

    func resolvedModelFileUrls(in directoryUrl: URL) -> [URL] {
        let base = directoryUrl.resolvingSymlinksInPath().standardizedFileURL
        return orderedModelFiles.map {
            base.appendingPathComponent($0, isDirectory: runtime == Self.runtimeCoreMl)
        }
    }

    func resolvedTokensFileUrl(in directoryUrl: URL) -> URL? {
        guard let tokensFile else { return nil }
        return directoryUrl
            .resolvingSymlinksInPath()
            .standardizedFileURL
            .appendingPathComponent(tokensFile, isDirectory: false)
    }

    private static func normalizeRelativePath(
        _ rawPath: String,
        requiredExtension: String?
    ) throws -> String {
        let trimmed = rawPath.trimmingCharacters(in: .whitespacesAndNewlines)
        let safePath: String
        do {
            safePath = try IosZipArchiveExtractor.validateRelativeEntryPath(trimmed)
        } catch {
            throw IosSpeechPackManifestError.unsafeRelativePath(rawPath)
        }

        if let requiredExtension, !safePath.lowercased().hasSuffix(requiredExtension) {
            throw IosSpeechPackManifestError.unsafeRelativePath(rawPath)
        }
        return safePath
    }

    private static func validateExtractedTarget(
        relativePath safePath: String,
        expectDirectoryBundle: Bool,
        canonicalDir: URL,
        canonicalPrefix: String
    ) throws {
        let targetUrl = canonicalDir
            .appendingPathComponent(safePath, isDirectory: expectDirectoryBundle)
            .standardizedFileURL
        let resolvedUrl = targetUrl.resolvingSymlinksInPath().standardizedFileURL
        guard targetUrl.path.hasPrefix(canonicalPrefix),
              resolvedUrl.path.hasPrefix(canonicalPrefix) else {
            throw IosSpeechPackManifestError.unsafeRelativePath(safePath)
        }

        let fm = FileManager.default
        let attrs: [FileAttributeKey: Any]
        do {
            attrs = try fm.attributesOfItem(atPath: targetUrl.path)
        } catch {
            throw IosSpeechPackManifestError.missingReferencedFile(safePath)
        }
        guard let fileType = attrs[.type] as? FileAttributeType,
              fileType != .typeSymbolicLink else {
            throw IosSpeechPackManifestError.unsafeRelativePath(safePath)
        }

        if expectDirectoryBundle {
            guard fileType == .typeDirectory else {
                throw IosSpeechPackManifestError.missingReferencedFile(safePath)
            }
            // Verify .mlmodelc bundle contains at least one non-empty regular file and zero symlinks.
            guard let enumerator = fm.enumerator(
                at: resolvedUrl,
                includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey],
                options: []
            ) else {
                throw IosSpeechPackManifestError.missingReferencedFile(safePath)
            }
            let bundlePrefix = resolvedUrl.path.hasSuffix("/") ? resolvedUrl.path : resolvedUrl.path + "/"
            var hasNonEmptyFile = false
            for case let childUrl as URL in enumerator {
                let values = try? childUrl.resourceValues(
                    forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]
                )
                if values?.isSymbolicLink == true {
                    throw IosSpeechPackManifestError.unsafeRelativePath(childUrl.path)
                }
                let childResolved = childUrl.resolvingSymlinksInPath().standardizedFileURL.path
                guard childResolved.hasPrefix(bundlePrefix) else {
                    throw IosSpeechPackManifestError.unsafeRelativePath(childUrl.path)
                }
                if values?.isRegularFile == true, let size = values?.fileSize, size > 0 {
                    hasNonEmptyFile = true
                }
            }
            guard hasNonEmptyFile else {
                throw IosSpeechPackManifestError.missingReferencedFile(safePath)
            }
        } else {
            guard fileType == .typeRegular,
                  let size = (attrs[.size] as? NSNumber)?.int64Value,
                  size > 0 else {
                throw IosSpeechPackManifestError.missingReferencedFile(safePath)
            }
        }
    }
}

struct IosLoadedSpeechPack: Equatable, Sendable {
    let packId: String
    let directoryPath: String
    let manifest: IosSpeechPackManifest
}

/// Thread-safe speech session lifecycle registry tracking loaded packs and deterministic
/// eviction on Gemma 4 inference start or iOS memory warnings (ADR-0010, ADR-0016).
final class IosSpeechPackSessionRegistry: @unchecked Sendable {
    private let lock = NSLock()
    private var loadedPacks: [String: IosLoadedSpeechPack] = [:]
    private var evictionCountStorage: Int = 0
    private let onEvictPack: (@Sendable (String) -> Void)?

    init(onEvictPack: (@Sendable (String) -> Void)? = nil) {
        self.onEvictPack = onEvictPack
    }

    var activePackIds: Set<String> {
        lock.lock()
        defer { lock.unlock() }
        return Set(loadedPacks.keys)
    }

    var evictionCount: Int {
        lock.lock()
        defer { lock.unlock() }
        return evictionCountStorage
    }

    func loadedPack(for packId: String) -> IosLoadedSpeechPack? {
        lock.lock()
        defer { lock.unlock() }
        return loadedPacks[packId]
    }

    @discardableResult
    func loadPack(packId: String, directoryPath: String) throws -> IosLoadedSpeechPack {
        let trimmedPath = directoryPath.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedPath.isEmpty else {
            throw IosSpeechPackManifestError.directoryMissing(directoryPath)
        }
        let directoryUrl = URL(fileURLWithPath: trimmedPath, isDirectory: true)
        let manifest = try IosSpeechPackManifest.loadAndValidate(
            in: directoryUrl,
            expectedPackId: packId
        )
        let loaded = IosLoadedSpeechPack(
            packId: packId,
            directoryPath: directoryUrl.path,
            manifest: manifest
        )
        lock.lock()
        loadedPacks[packId] = loaded
        lock.unlock()
        return loaded
    }

    func evictPack(packId: String) {
        let removed: Bool
        lock.lock()
        removed = loadedPacks.removeValue(forKey: packId) != nil
        if removed {
            evictionCountStorage += 1
        }
        lock.unlock()
        if removed {
            onEvictPack?(packId)
        }
    }

    func evictAllSessions() {
        let evictedIds: [String]
        lock.lock()
        evictedIds = Array(loadedPacks.keys)
        loadedPacks.removeAll()
        evictionCountStorage += 1
        lock.unlock()
        for packId in evictedIds {
            onEvictPack?(packId)
        }
    }
}

/// Safe single-segment disk cleanup for obsolete ONNX/legacy model pack directories and
/// transfer artifacts during startup upgrade reconciliation (ADR-0016).
enum IosSpeechPackStorageCleanup {
    private static let obsoleteSuffixes: [String] = [
        "",
        ".litertlm",
        ".zip",
        ".part",
        ".litertlm.part",
        IosZipArchiveExtractor.stagingSuffix,
        ".staging",
        ".commit-backup",
    ]

    static func validateSafeSingleSegment(_ rawName: String) -> String? {
        let trimmed = rawName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              !trimmed.utf8.contains(0),
              trimmed != ".",
              trimmed != "..",
              !trimmed.contains("/"),
              !trimmed.contains("\\"),
              !trimmed.contains(":"),
              trimmed != IosZipArchiveExtractor.verifiedMarkerFileName,
              trimmed != IosSpeechPackManifest.manifestFileName else {
            return nil
        }
        return trimmed
    }

    static func deleteObsoletePackFiles(localFileName: String, in storageDir: URL) {
        guard let safeName = validateSafeSingleSegment(localFileName) else {
            speechRuntimeLogger.warning(
                "Bỏ qua xóa gói cũ với tên không an toàn: \(localFileName, privacy: .public)"
            )
            return
        }
        let fm = FileManager.default
        guard fm.fileExists(atPath: storageDir.path) else {
            return
        }
        let canonicalRoot = storageDir.resolvingSymlinksInPath().standardizedFileURL
        let rootPrefix = canonicalRoot.path.hasSuffix("/")
            ? canonicalRoot.path
            : canonicalRoot.path + "/"

        for suffix in obsoleteSuffixes {
            let candidate = canonicalRoot.appendingPathComponent("\(safeName)\(suffix)")
            guard candidate.standardizedFileURL.path.hasPrefix(rootPrefix) else {
                continue
            }
            var isSymlink = false
            if let attrs = try? fm.attributesOfItem(atPath: candidate.path),
               let fileType = attrs[.type] as? FileAttributeType {
                isSymlink = (fileType == .typeSymbolicLink)
            } else {
                continue
            }
            if !isSymlink {
                let resolved = candidate.resolvingSymlinksInPath().standardizedFileURL
                guard resolved.path.hasPrefix(rootPrefix) else {
                    continue
                }
            }
            do {
                try fm.removeItem(at: candidate)
            } catch {
                speechRuntimeLogger.warning(
                    "Không thể xóa tệp gói cũ \(candidate.lastPathComponent, privacy: .public): \(error.localizedDescription, privacy: .public)"
                )
            }
        }
    }
}
