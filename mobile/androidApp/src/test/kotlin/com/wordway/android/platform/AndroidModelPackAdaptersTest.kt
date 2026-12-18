package com.wordway.android.platform

import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.packs.PlatformOs
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(Locale.US, byte) }

private fun testDescriptor(
    id: String = "pack-test-v1",
    localFileName: String = "$id.litertlm",
    sizeBytes: Long = 1024L,
    checksumSha256: String = "0".repeat(64),
): ModelPackDescriptor =
    ModelPackDescriptor(
        id = id,
        tier = ModelPackTier.CORE_OFFLINE,
        targetLanguage = null,
        displayName = "Test Pack $id",
        version = "1.0.0",
        sizeBytes = sizeBytes,
        checksumSha256 = checksumSha256,
        fileName = localFileName,
        localFileName = localFileName,
    )

class AndroidModelPackAdaptersTest {
    @Test
    fun `transfer adapter does not auto-follow HTTP 302 and returns Location without invoking onChunk`() =
        runBlocking {
            LoopbackHttpServer { req, out ->
                when (req.path) {
                    "/resolve/pack.litertlm" -> {
                        val response =
                            "HTTP/1.1 302 Found\r\n" +
                                "Location: /cdn/blobs/pack.litertlm\r\n" +
                                "Content-Length: 0\r\n" +
                                "Connection: close\r\n\r\n"
                        out.write(response.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                    else -> {
                        val response =
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Length: 4\r\n" +
                                "Connection: close\r\n\r\n" +
                                "FAIL"
                        out.write(response.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                }
            }.use { server ->
                AndroidModelPackTransferAdapter(connectivityChecker = ConnectivityChecker { true }).use { adapter ->
                    var observedHeaders: SingleHopHeaders? = null
                    val chunkCalls = AtomicInteger(0)

                    val outcome =
                        adapter.executeSingleHop(
                            request = SingleHopRequest(url = "${server.baseUrl}/resolve/pack.litertlm"),
                            cancellation = TransferCancellationToken(),
                            onHeaders = { headers ->
                                observedHeaders = headers
                                false
                            },
                            onChunk = { _, _ -> chunkCalls.incrementAndGet() },
                        )

                    val completed = assertIs<SingleHopOutcome.Completed>(outcome)
                    assertEquals(302, completed.headers.statusCode)
                    assertEquals("/cdn/blobs/pack.litertlm", completed.headers.location)
                    assertEquals(0L, completed.bytesStreamed)
                    assertEquals(completed.headers, observedHeaders)
                    assertEquals(0, chunkCalls.get(), "onChunk must not fire when onHeaders returns false")
                    assertEquals(
                        listOf("/resolve/pack.litertlm"),
                        server.recordedRequests.map { it.path },
                        "Transfer adapter must not auto-follow HTTP 302 redirects",
                    )
                }
            }
        }

    @Test
    fun `transfer adapter forwards Range and custom headers on HTTP 206 and streams payload chunks`() =
        runBlocking {
            val fullPayload = ByteArray(160 * 1024) { idx -> ((idx * 37 + 11) and 0xFF).toByte() }
            val startOffset = 32 * 1024
            val expectedSlice = fullPayload.copyOfRange(startOffset, fullPayload.size)

            LoopbackHttpServer { _, out ->
                val head =
                    "HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Type: application/octet-stream\r\n" +
                        "Content-Range: bytes $startOffset-${fullPayload.size - 1}/${fullPayload.size}\r\n" +
                        "Content-Length: ${expectedSlice.size}\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.UTF_8))
                out.write(expectedSlice)
                out.flush()
            }.use { server ->
                AndroidModelPackTransferAdapter(connectivityChecker = ConnectivityChecker { true }).use { adapter ->
                    val received = ByteArrayOutputStream()
                    val chunkCount = AtomicInteger(0)

                    val outcome =
                        adapter.executeSingleHop(
                            request =
                                SingleHopRequest(
                                    url = "${server.baseUrl}/cdn/pack.litertlm",
                                    rangeHeader = "bytes=$startOffset-",
                                    headers =
                                        mapOf(
                                            "Accept-Encoding" to "identity",
                                            "User-Agent" to "Wordway/1.0.0",
                                            "X-Wordway-Check" to "single-hop",
                                        ),
                                ),
                            cancellation = TransferCancellationToken(),
                            onHeaders = { headers -> headers.statusCode == 206 },
                            onChunk = { buffer, length ->
                                chunkCount.incrementAndGet()
                                received.write(buffer, 0, length)
                            },
                        )

                    val completed = assertIs<SingleHopOutcome.Completed>(outcome)
                    assertEquals(206, completed.headers.statusCode)
                    assertEquals(
                        "bytes $startOffset-${fullPayload.size - 1}/${fullPayload.size}",
                        completed.headers.contentRange,
                    )
                    assertEquals(expectedSlice.size.toLong(), completed.headers.contentLength)
                    assertEquals(expectedSlice.size.toLong(), completed.bytesStreamed)
                    assertTrue(chunkCount.get() >= 2, "128 KB slice should stream across multiple 64 KB reads")
                    assertContentEquals(expectedSlice, received.toByteArray())

                    assertEquals(1, server.recordedRequests.size)
                    val recorded = server.recordedRequests[0]
                    assertEquals("GET", recorded.method)
                    assertEquals("bytes=$startOffset-", recorded.headers["range"])
                    assertEquals("identity", recorded.headers["accept-encoding"])
                    assertEquals("Wordway/1.0.0", recorded.headers["user-agent"])
                    assertEquals("single-hop", recorded.headers["x-wordway-check"])
                }
            }
        }

    @Test
    fun `transfer adapter aborts blocked socket read immediately when cancellation token cancels off-thread`() =
        runBlocking {
            val firstChunk = ByteArray(16 * 1024) { idx -> (idx and 0xFF).toByte() }
            val firstChunkReceived = CountDownLatch(1)
            val releaseServer = CountDownLatch(1)

            LoopbackHttpServer { _, out ->
                val head =
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/octet-stream\r\n" +
                        "Content-Length: ${1024 * 1024}\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.UTF_8))
                out.write(firstChunk)
                out.flush()
                // Hold connection open far longer than test timeout to verify immediate socket abort on cancel.
                releaseServer.await(15, TimeUnit.SECONDS)
            }.use { server ->
                try {
                    AndroidModelPackTransferAdapter(connectivityChecker = ConnectivityChecker { true }).use { adapter ->
                        val cancellation = TransferCancellationToken()

                        val transferDeferred =
                            async(Dispatchers.IO) {
                                adapter.executeSingleHop(
                                    request =
                                        SingleHopRequest(
                                            url = "${server.baseUrl}/stalled.litertlm",
                                            connectTimeoutMs = 5_000,
                                            readTimeoutMs = 15_000,
                                        ),
                                    cancellation = cancellation,
                                    onHeaders = { headers -> headers.statusCode == 200 },
                                    onChunk = { _, length ->
                                        if (length > 0) {
                                            firstChunkReceived.countDown()
                                        }
                                    },
                                )
                            }

                        assertTrue(
                            firstChunkReceived.await(5, TimeUnit.SECONDS),
                            "Adapter should deliver initial bytes before stalling on socket read",
                        )

                        cancellation.cancel()
                        val outcome = withTimeout(3_000L) { transferDeferred.await() }
                        assertEquals(SingleHopOutcome.Cancelled, outcome)
                    }
                } finally {
                    releaseServer.countDown()
                }
            }
        }

    @Test
    fun `storage adapter openPartWriter writes at startOffset with fsync and reports exact partFileSize`() {
        val tempDir = Files.createTempDirectory("wordway-storage-part-writer").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val desc = testDescriptor(id = "part-writer-pack")

            val firstPayload = ByteArray(100) { 0x1A }
            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(firstPayload, 0, firstPayload.size)
                writer.sync()
            }
            assertEquals(100L, storage.partFileSize(desc))

            // Truncate back to offset 40 and append 30 new bytes
            val resumePayload = ByteArray(30) { 0x2B }
            storage.openPartWriter(desc, startOffset = 40L).use { writer ->
                writer.write(resumePayload, 0, resumePayload.size)
                writer.sync()
            }
            assertEquals(70L, storage.partFileSize(desc))

            val actualBytes = File(tempDir, "${desc.localFileName}.part").readBytes()
            val expectedBytes = ByteArray(40) { 0x1A } + ByteArray(30) { 0x2B }
            assertContentEquals(expectedBytes, actualBytes)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `storage adapter computeSha256Hex produces lowercase SHA-256 and respects cancellation`() {
        val tempDir = Files.createTempDirectory("wordway-storage-sha256").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val payload = ByteArray(192 * 1024) { idx -> ((idx * 17 + 5) and 0xFF).toByte() }
            val expectedSha = sha256Hex(payload)
            val desc = testDescriptor(id = "sha-pack", sizeBytes = payload.size.toLong(), checksumSha256 = expectedSha)

            // Missing file returns null
            assertNull(storage.computeSha256Hex(desc, fromPartFile = true))

            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(payload, 0, payload.size)
                writer.sync()
            }

            val actualPartSha = storage.computeSha256Hex(desc, fromPartFile = true)
            assertEquals(expectedSha, actualPartSha)
            assertEquals(actualPartSha?.lowercase(Locale.US), actualPartSha)
            assertEquals(64, actualPartSha?.length)

            val cancelledToken = TransferCancellationToken().apply { cancel() }
            assertNull(
                storage.computeSha256Hex(desc, fromPartFile = true, cancellation = cancelledToken),
                "computeSha256Hex must return null when cancellation token is already cancelled",
            )

            storage.atomicCommitPart(desc)
            assertEquals(expectedSha, storage.computeSha256Hex(desc, fromPartFile = false))
            assertNull(storage.computeSha256Hex(desc, fromPartFile = true))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `storage adapter atomicCommitPart replaces existing installed file and removes part file`() {
        val tempDir = Files.createTempDirectory("wordway-storage-atomic-commit").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val desc = testDescriptor(id = "atomic-pack")
            val oldBytes = "old-model-weights".encodeToByteArray()
            val newBytes = "new-verified-model-weights".encodeToByteArray()

            File(tempDir, desc.localFileName).writeBytes(oldBytes)
            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(newBytes, 0, newBytes.size)
                writer.sync()
            }

            val committedPath = storage.atomicCommitPart(desc)
            val targetFile = File(tempDir, desc.localFileName)

            assertEquals(targetFile.absolutePath, committedPath)
            assertEquals(targetFile.absolutePath, storage.installedFilePath(desc))
            assertContentEquals(newBytes, targetFile.readBytes())
            assertEquals(0L, storage.partFileSize(desc))
            assertFalse(File(tempDir, "${desc.localFileName}.part").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `storage adapter scanFiles detects installed vs part files and deletePackFiles cleans up`() {
        val tempDir = Files.createTempDirectory("wordway-storage-scan-delete").toFile()
        try {
            val storage =
                AndroidModelPackStorageAdapter(
                    storageDir = tempDir,
                    freeStorageBytesProvider = { 512L * 1024L * 1024L },
                )
            val installedDesc = testDescriptor(id = "installed-pack")
            val partialDesc = testDescriptor(id = "partial-pack")
            val emptyDesc = testDescriptor(id = "empty-pack")
            val absentDesc = testDescriptor(id = "absent-pack")

            File(tempDir, installedDesc.localFileName).writeBytes(ByteArray(2048) { 1 })
            File(tempDir, "${partialDesc.localFileName}.part").writeBytes(ByteArray(4096) { 2 })
            File(tempDir, emptyDesc.localFileName).writeBytes(ByteArray(0))
            File(tempDir, "${emptyDesc.localFileName}.part").writeBytes(ByteArray(0))

            assertEquals(512L * 1024L * 1024L, storage.freeStorageBytes())

            val scan = storage.scanFiles(listOf(installedDesc, partialDesc, emptyDesc, absentDesc))
            assertEquals(setOf(installedDesc.id), scan.installedPackIds)
            assertEquals(mapOf(partialDesc.id to 4096L), scan.partialBytesByPackId)

            // Create stray part next to installed file and verify selective deletion
            File(tempDir, "${installedDesc.localFileName}.part").writeBytes(ByteArray(512) { 3 })
            storage.deletePackFiles(installedDesc, deleteInstalled = false, deletePart = true)
            assertNotNull(storage.installedFilePath(installedDesc))
            assertEquals(0L, storage.partFileSize(installedDesc))

            // Full deletion removes both installed and part files
            File(tempDir, "${installedDesc.localFileName}.part").writeBytes(ByteArray(512) { 3 })
            storage.deletePackFiles(installedDesc, deleteInstalled = true, deletePart = true)
            assertNull(storage.installedFilePath(installedDesc))
            assertEquals(0L, storage.partFileSize(installedDesc))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `benchmark adapter forwards device probe and guards benchmark execution`() =
        runBlocking {
            val tempDir = Files.createTempDirectory("wordway-benchmark-adapter").toFile()
            try {
                val expectedCaps =
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 8192,
                        availableMemoryMb = 4096,
                        freeStorageMb = 16384L,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 34,
                    )
                val expectedMetrics =
                    OfflineBenchmarkMetrics(
                        packId = "core-pack",
                        initTimeMs = 900L,
                        ttftMs = 650L,
                        prefillTokensPerSec = 42.0,
                        decodeTokensPerSec = 18.5,
                        ramUsedMb = 2400,
                        recordedAtUtcMs = 1_700_000_000_000L,
                    )
                val invoked = AtomicInteger(0)
                val adapter =
                    AndroidModelPackBenchmarkAdapter(
                        deviceProbe = { expectedCaps },
                        benchmarkRunner = { file, packId ->
                            invoked.incrementAndGet()
                            assertTrue(file.isFile)
                            assertEquals("core-pack", packId)
                            expectedMetrics
                        },
                    )

                assertEquals(expectedCaps, adapter.probeDeviceCapabilities())

                // Missing file returns null without invoking runner
                val missingPath = File(tempDir, "missing.litertlm").absolutePath
                assertNull(adapter.runBenchmark("core-pack", missingPath, TransferCancellationToken()))
                assertEquals(0, invoked.get())

                val modelFile = File(tempDir, "core-pack.litertlm").apply { writeBytes(ByteArray(128) { 7 }) }

                // Cancelled token returns null without invoking runner
                val cancelled = TransferCancellationToken().apply { cancel() }
                assertNull(adapter.runBenchmark("core-pack", modelFile.absolutePath, cancelled))
                assertEquals(0, invoked.get())

                // Valid file executes benchmark runner
                val result = adapter.runBenchmark("core-pack", modelFile.absolutePath, TransferCancellationToken())
                assertEquals(expectedMetrics, result)
                assertEquals(1, invoked.get())
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `transfer adapter prioritizes IPv4 ahead of IPv6 when hostResolver returns mixed addresses`() =
        runBlocking {
            val payload = "FAST_IPV4_OK".toByteArray(StandardCharsets.UTF_8)
            LoopbackHttpServer { _, out ->
                val head =
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.UTF_8))
                out.write(payload)
                out.flush()
            }.use { server ->
                val port = server.baseUrl.substringAfterLast(":").toInt()
                val ipv6FirstList =
                    listOf(
                        // Non-routable IPv6 documentation prefix listed before loopback IPv4
                        InetAddress.getByName("2001:db8::1"),
                        InetAddress.getByName("127.0.0.1"),
                    )
                AndroidModelPackTransferAdapter(
                    connectivityChecker = ConnectivityChecker { true },
                    hostResolver = { ipv6FirstList },
                ).use { adapter ->
                    val received = ByteArrayOutputStream()
                    val outcome =
                        adapter.executeSingleHop(
                            request =
                                SingleHopRequest(
                                    url = "http://mock-hf.example.test:$port/model.litertlm",
                                    connectTimeoutMs = 4_000,
                                    readTimeoutMs = 4_000,
                                ),
                            cancellation = TransferCancellationToken(),
                            onHeaders = { headers -> headers.statusCode == 200 },
                            onChunk = { buffer, len -> received.write(buffer, 0, len) },
                        )
                    val completed = assertIs<SingleHopOutcome.Completed>(outcome)
                    assertEquals(200, completed.headers.statusCode)
                    assertContentEquals(payload, received.toByteArray())
                }
            }
        }

    @Test
    fun `transfer adapter reuses HTTP keep-alive sockets and streams chunked transfer encoding cleanly`() =
        runBlocking {
            val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            val acceptedConnections = AtomicInteger(0)
            val requestPaths = mutableListOf<String>()
            val running = AtomicBoolean(true)

            val serverThread =
                thread(isDaemon = true, name = "wordway-keepalive-test-server") {
                    while (running.get()) {
                        val client =
                            try {
                                serverSocket.accept()
                            } catch (_: SocketException) {
                                break
                            }
                        acceptedConnections.incrementAndGet()
                        runCatching {
                            client.use { socket ->
                                val input = BufferedInputStream(socket.getInputStream())
                                val out = socket.getOutputStream()
                                while (running.get()) {
                                    val firstLine = readLineAscii(input) ?: break
                                    val reqPath = firstLine.split(" ").getOrElse(1) { "/" }
                                    synchronized(requestPaths) { requestPaths.add(reqPath) }
                                    while (true) {
                                        val hdr = readLineAscii(input) ?: break
                                        if (hdr.isEmpty()) break
                                    }
                                    when (reqPath) {
                                        "/hop1" -> {
                                            val redirectBody = "Redirecting".toByteArray(StandardCharsets.UTF_8)
                                            val head =
                                                "HTTP/1.1 302 Found\r\n" +
                                                    "Location: /hop2\r\n" +
                                                    "Content-Length: ${redirectBody.size}\r\n" +
                                                    "Connection: keep-alive\r\n\r\n"
                                            out.write(head.toByteArray(StandardCharsets.UTF_8))
                                            out.write(redirectBody)
                                            out.flush()
                                        }
                                        "/hop2" -> {
                                            val partA = "CHUNK_ONE_"
                                            val partB = "CHUNK_TWO_DONE"
                                            val chunkedBody =
                                                "${partA.length.toString(16)}\r\n$partA\r\n" +
                                                    "${partB.length.toString(16)}\r\n$partB\r\n" +
                                                    "0\r\n\r\n"
                                            val head =
                                                "HTTP/1.1 200 OK\r\n" +
                                                    "Transfer-Encoding: chunked\r\n" +
                                                    "Connection: keep-alive\r\n\r\n"
                                            out.write(head.toByteArray(StandardCharsets.UTF_8))
                                            out.write(chunkedBody.toByteArray(StandardCharsets.UTF_8))
                                            out.flush()
                                        }
                                        else -> {
                                            val bytes = "FILE_THREE".toByteArray(StandardCharsets.UTF_8)
                                            val head =
                                                "HTTP/1.1 200 OK\r\n" +
                                                    "Content-Length: ${bytes.size}\r\n" +
                                                    "Connection: close\r\n\r\n"
                                            out.write(head.toByteArray(StandardCharsets.UTF_8))
                                            out.write(bytes)
                                            out.flush()
                                            return@use
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

            try {
                val base = "http://127.0.0.1:${serverSocket.localPort}"
                AndroidModelPackTransferAdapter(connectivityChecker = ConnectivityChecker { true }).use { adapter ->
                    // Hop 1: 302 with tiny drainable body stays pooled
                    val hop1 =
                        adapter.executeSingleHop(
                            request = SingleHopRequest(url = "$base/hop1"),
                            cancellation = TransferCancellationToken(),
                            onHeaders = { headers -> headers.statusCode == 200 },
                            onChunk = { _, _ -> },
                        )
                    assertEquals(302, assertIs<SingleHopOutcome.Completed>(hop1).headers.statusCode)

                    // Hop 2: Chunked 200 reuses exact same TCP socket!
                    val chunkedOut = ByteArrayOutputStream()
                    val hop2 =
                        adapter.executeSingleHop(
                            request = SingleHopRequest(url = "$base/hop2"),
                            cancellation = TransferCancellationToken(),
                            onHeaders = { headers -> headers.statusCode == 200 },
                            onChunk = { buf, len -> chunkedOut.write(buf, 0, len) },
                        )
                    assertEquals(200, assertIs<SingleHopOutcome.Completed>(hop2).headers.statusCode)
                    assertEquals("CHUNK_ONE_CHUNK_TWO_DONE", String(chunkedOut.toByteArray(), StandardCharsets.UTF_8))

                    // Hop 3: Next file reuses exact same TCP socket!
                    val hop3Out = ByteArrayOutputStream()
                    val hop3 =
                        adapter.executeSingleHop(
                            request = SingleHopRequest(url = "$base/file3"),
                            cancellation = TransferCancellationToken(),
                            onHeaders = { headers -> headers.statusCode == 200 },
                            onChunk = { buf, len -> hop3Out.write(buf, 0, len) },
                        )
                    assertEquals(200, assertIs<SingleHopOutcome.Completed>(hop3).headers.statusCode)
                    assertEquals("FILE_THREE", String(hop3Out.toByteArray(), StandardCharsets.UTF_8))

                    assertEquals(1, acceptedConnections.get(), "All 3 sequential requests must reuse 1 socket")
                    assertEquals(listOf("/hop1", "/hop2", "/file3"), requestPaths)
                }
            } finally {
                running.set(false)
                runCatching { serverSocket.close() }
                serverThread.join(1_000L)
            }
        }

    @Test
    fun `deleteObsoletePackFiles removes all legacy directories and temp suffixes inside storageDir only`() {
        val tempDir = Files.createTempDirectory("wordway-obsolete-pack-cleanup").toFile()
        val outsideDir = Files.createTempDirectory("wordway-outside-sentinel").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val baseName = "asr-whisper-base-int8"
            val targets =
                listOf(
                    File(tempDir, baseName).apply {
                        mkdirs()
                        File(this, "encoder.onnx").writeBytes(byteArrayOf(1, 2, 3))
                    },
                    File(tempDir, "$baseName.litertlm").apply { writeBytes(byteArrayOf(4)) },
                    File(tempDir, "$baseName.part").apply { writeBytes(byteArrayOf(5)) },
                    File(tempDir, "$baseName.staging").apply {
                        mkdirs()
                        File(this, "partial.onnx").writeBytes(byteArrayOf(6))
                    },
                    File(tempDir, "$baseName.extracting").apply {
                        mkdirs()
                        File(this, "tmp").writeBytes(byteArrayOf(7))
                    },
                )
            val unrelatedKept = File(tempDir, "tts-supertonic3-multilang-v1").apply { mkdirs() }
            val outsideSentinel = File(outsideDir, baseName).apply { writeBytes(byteArrayOf(9)) }

            storage.deleteObsoletePackFiles(baseName)
            targets.forEach { target ->
                assertFalse(target.exists(), "Expected obsolete artifact ${target.name} to be deleted")
            }
            assertTrue(unrelatedKept.isDirectory, "Unrelated installed pack must remain untouched")

            // Unsafe traversal inputs must never escape storageDir
            storage.deleteObsoletePackFiles("../${outsideDir.name}/$baseName")
            storage.deleteObsoletePackFiles("")
            assertTrue(outsideSentinel.isFile)
        } finally {
            tempDir.deleteRecursively()
            outsideDir.deleteRecursively()
        }
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString(StandardCharsets.ISO_8859_1.name())
            if (b == '\n'.code) {
                val arr = baos.toByteArray()
                val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, len, StandardCharsets.ISO_8859_1)
            }
            baos.write(b)
            prev = b
        }
    }
}
