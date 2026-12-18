package com.wordway.android.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import android.os.StatFs
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackDiskScan
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.packs.PartFileWriter
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.speech.SpeechPackManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

private const val STREAM_BUFFER_BYTES = 64 * 1024
private const val SOCKET_RECEIVE_BUFFER_BYTES = 256 * 1024
private const val READ_POLL_INTERVAL_MS = 250
private const val PER_IP_CONNECT_TIMEOUT_MS = 3_500
private const val DNS_TYPE_A_TIMEOUT_MS = 2_500L
private const val DNS_CACHE_TTL_MS = 5L * 60_000L
private const val KEEP_ALIVE_IDLE_TTL_MS = 45_000L
private const val MAX_POOL_PER_HOST = 4
private const val MAX_REUSABLE_DRAIN_BYTES = 8L * 1024L
private val IPV4_LITERAL_REGEX = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")
private const val MODEL_PACKS_STORAGE_SUBDIR = "model_packs"
private const val MAX_ZIP_ARCHIVE_ENTRIES = 512
private const val MIN_ZIP_UNCOMPRESSED_LIMIT_BYTES = 64L * 1024L * 1024L

/**
 * Checks whether the device currently has an unmetered Wi-Fi (or bridged Ethernet) connection.
 */
fun interface ConnectivityChecker {
    fun isOnWifi(): Boolean
}

/**
 * Real Android connectivity probe using [ConnectivityManager] (`TRANSPORT_WIFI` + `TRANSPORT_ETHERNET`
 * fallback so Android Emulator and MuMuPlayer bridged networks are accurately treated as Wi-Fi).
 */
class AndroidConnectivityChecker(
    private val context: Context,
) : ConnectivityChecker {
    override fun isOnWifi(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}

/**
 * Thin Android OS HTTP single-hop adapter behind [ModelPackTransferPort] (ADR-0008).
 *
 * Disables automatic redirect following (`instanceFollowRedirects = false`) and performs zero
 * protocol policy, EMA calculation, or SQLite calls — KMP `ModelPacksModule` owns all redirect,
 * Range/206/416, retry, and telemetry semantics.
 */
class AndroidModelPackTransferAdapter(
    private val connectivityChecker: ConnectivityChecker = ConnectivityChecker { true },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val hostResolver: ((String) -> List<InetAddress>)? = null,
) : ModelPackTransferPort,
    AutoCloseable {
    constructor(context: Context) : this(
        connectivityChecker = AndroidConnectivityChecker(context.applicationContext),
    )

    private val disconnectScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val dnsExecutor =
        Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "WordwayModelPackDns").apply { isDaemon = true }
        }
    private val fastEngine =
        FastHttpTransferEngine(
            dnsExecutor = dnsExecutor,
            hostResolver = hostResolver,
        )

    override fun close() {
        fastEngine.close()
        dnsExecutor.shutdownNow()
        disconnectScope.cancel()
    }

    override fun isOnWifi(): Boolean = connectivityChecker.isOnWifi()

    override suspend fun executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome =
        withContext(ioDispatcher) {
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return@withContext SingleHopOutcome.Cancelled
            }

            val uri =
                try {
                    URI(request.url)
                } catch (ex: Exception) {
                    return@withContext SingleHopOutcome.TransportError(
                        ex.message ?: "URL không hợp lệ: ${request.url}",
                    )
                }

            val proxies = runCatching { ProxySelector.getDefault()?.select(uri) }.getOrNull().orEmpty()
            val usesProxy = proxies.any { it.type() != Proxy.Type.DIRECT }
            if (usesProxy) {
                executeSingleHopViaHttpUrlConnection(
                    request = request,
                    url = uri.toURL(),
                    cancellation = cancellation,
                    onHeaders = onHeaders,
                    onChunk = onChunk,
                )
            } else {
                fastEngine.executeSingleHop(
                    uri = uri,
                    request = request,
                    cancellation = cancellation,
                    onHeaders = onHeaders,
                    onChunk = onChunk,
                )
            }
        }

    private suspend fun executeSingleHopViaHttpUrlConnection(
        request: SingleHopRequest,
        url: URL,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome {
        var connection: HttpURLConnection? = null
        var unregisterCancel: (() -> Unit)? = null
        var jobCancelHandle: DisposableHandle? = null
        return try {
            val conn =
                (url.openConnection() as? HttpURLConnection)
                    ?: return SingleHopOutcome.TransportError(
                        "Không thể mở kết nối HTTP cho ${request.url}",
                    )
            connection = conn
            conn.instanceFollowRedirects = false
            conn.connectTimeout = request.connectTimeoutMs
            conn.readTimeout = effectiveReadTimeoutMs(request.readTimeoutMs)
            conn.useCaches = false
            conn.doInput = true
            conn.requestMethod = "GET"
            request.headers.forEach { (key, value) ->
                conn.setRequestProperty(key, value)
            }
            request.rangeHeader?.takeIf { it.isNotBlank() }?.let { range ->
                conn.setRequestProperty("Range", range)
            }

            unregisterCancel =
                cancellation.onCancel {
                    disconnectAsync(conn)
                }
            jobCancelHandle =
                currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        disconnectAsync(conn)
                    }
                }

            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return SingleHopOutcome.Cancelled
            }

            val statusCode = conn.responseCode
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return SingleHopOutcome.Cancelled
            }

            val headers =
                SingleHopHeaders(
                    statusCode = statusCode,
                    location = conn.getHeaderField("Location"),
                    contentRange = conn.getHeaderField("Content-Range"),
                    contentLength = conn.contentLengthLong.takeIf { it >= 0L },
                )

            val shouldStreamBody = onHeaders(headers)
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return SingleHopOutcome.Cancelled
            }
            if (!shouldStreamBody) {
                return SingleHopOutcome.Completed(headers = headers, bytesStreamed = 0L)
            }

            var streamed = 0L
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            conn.inputStream.use { input ->
                var idleReadMs = 0L
                while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
                    val readStartNs = System.nanoTime()
                    val read =
                        try {
                            input.read(buffer)
                        } catch (timeout: SocketTimeoutException) {
                            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                                return SingleHopOutcome.Cancelled
                            }
                            idleReadMs +=
                                TimeUnit.NANOSECONDS
                                    .toMillis(System.nanoTime() - readStartNs)
                                    .coerceAtLeast(1L)
                            if (idleReadMs >= request.readTimeoutMs.toLong()) {
                                throw timeout
                            }
                            continue
                        }
                    idleReadMs = 0L
                    if (read == -1) break
                    if (read == 0) continue
                    if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                        return SingleHopOutcome.Cancelled
                    }
                    onChunk(buffer, read)
                    streamed += read
                }
            }
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                SingleHopOutcome.Cancelled
            } else {
                SingleHopOutcome.Completed(headers = headers, bytesStreamed = streamed)
            }
        } catch (_: CancellationException) {
            SingleHopOutcome.Cancelled
        } catch (ex: Exception) {
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                SingleHopOutcome.Cancelled
            } else {
                SingleHopOutcome.TransportError(ex.message ?: ex.javaClass.simpleName)
            }
        } finally {
            unregisterCancel?.invoke()
            jobCancelHandle?.dispose()
            connection?.let { conn -> runCatching { conn.disconnect() } }
        }
    }

    private fun disconnectAsync(connection: HttpURLConnection) {
        disconnectScope.launch {
            runCatching { connection.disconnect() }
        }
    }
}

private fun effectiveReadTimeoutMs(readTimeoutMs: Int): Int =
    if (Build.VERSION.SDK_INT == 0) {
        minOf(readTimeoutMs, READ_POLL_INTERVAL_MS).coerceAtLeast(1)
    } else {
        readTimeoutMs.coerceAtLeast(1)
    }

/**
 * High-speed HTTP/1.1 keep-alive single-hop client with IPv4-first DNS caching and Q+ `DnsResolver.TYPE_A`
 * lookup so mobile transfers bypass broken ISP IPv6 routes and reuse warm CDN/resolver TLS sockets.
 */
internal class FastHttpTransferEngine(
    private val dnsExecutor: Executor,
    private val hostResolver: ((String) -> List<InetAddress>)? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private data class PoolKey(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    private data class CachedDnsEntry(
        val addresses: List<InetAddress>,
        val cachedAtMs: Long,
    )

    private class PooledSocket(
        val key: PoolKey,
        val socket: Socket,
        val input: BufferedInputStream,
        val output: OutputStream,
        var lastUsedAtMs: Long,
    )

    private data class ParsedHttpResponse(
        val headers: SingleHopHeaders,
        val serverWantsClose: Boolean,
        val isChunked: Boolean,
    )

    private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()
    private val poolLock = Any()
    private val connectionPool = mutableMapOf<PoolKey, ArrayDeque<PooledSocket>>()

    override fun close() {
        val drained =
            synchronized(poolLock) {
                val all = mutableListOf<PooledSocket>()
                connectionPool.values.forEach { queue ->
                    while (queue.isNotEmpty()) {
                        all.add(queue.removeFirst())
                    }
                }
                connectionPool.clear()
                all
            }
        drained.forEach { closeQuietly(it.socket) }
        dnsCache.clear()
    }

    suspend fun executeSingleHop(
        uri: URI,
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome {
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val isHttps =
            when (scheme) {
                "https" -> true
                "http" -> false
                else ->
                    return SingleHopOutcome.TransportError("Không hỗ trợ giao thức tải: $scheme")
            }
        val host =
            uri.host?.trim()?.takeIf { it.isNotEmpty() }
                ?: return SingleHopOutcome.TransportError("URL tải xuống thiếu tên miền hợp lệ.")
        val port =
            if (uri.port > 0) {
                uri.port
            } else if (isHttps) {
                443
            } else {
                80
            }
        val key = PoolKey(scheme = scheme, host = host.lowercase(Locale.US), port = port)

        val rawPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val rawQuery = uri.rawQuery?.let { "?$it" }.orEmpty()
        val requestTarget = "$rawPath$rawQuery"
        val defaultPort = if (isHttps) 443 else 80
        val hostHeader = if (port == defaultPort) host else "$host:$port"
        val requestBytes = buildHttpRequestBytes(request, requestTarget, hostHeader)
        val pollTimeoutMs = effectiveReadTimeoutMs(request.readTimeoutMs)

        val activeSocketRef = AtomicReference<Socket?>(null)
        val unregisterCancel = cancellation.onCancel { closeQuietly(activeSocketRef.get()) }
        val jobCancelHandle =
            currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    closeQuietly(activeSocketRef.get())
                }
            }

        var currentConn: PooledSocket? = null
        var returnedToPool = false
        return try {
            var parsedResponse: ParsedHttpResponse? = null
            var borrowedConn = borrowPooledSocket(key)
            if (borrowedConn != null) {
                currentConn = borrowedConn
                activeSocketRef.set(borrowedConn.socket)
                borrowedConn.socket.soTimeout = pollTimeoutMs
                val pooledParsed =
                    try {
                        borrowedConn.output.write(requestBytes)
                        borrowedConn.output.flush()
                        parseStatusAndHeaders(
                            input = borrowedConn.input,
                            readTimeoutMs = request.readTimeoutMs,
                            cancellation = cancellation,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                if (pooledParsed != null) {
                    parsedResponse = pooledParsed
                } else {
                    activeSocketRef.set(null)
                    closeQuietly(borrowedConn.socket)
                    currentConn = null
                    borrowedConn = null
                }
            }

            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return SingleHopOutcome.Cancelled
            }

            if (parsedResponse == null) {
                val freshConn =
                    openFreshConnection(
                        key = key,
                        originalHost = host,
                        isHttps = isHttps,
                        connectTimeoutMs = request.connectTimeoutMs,
                        pollTimeoutMs = pollTimeoutMs,
                        cancellation = cancellation,
                        activeSocketRef = activeSocketRef,
                    )
                currentConn = freshConn
                activeSocketRef.set(freshConn.socket)
                freshConn.output.write(requestBytes)
                freshConn.output.flush()
                parsedResponse =
                    parseStatusAndHeaders(
                        input = freshConn.input,
                        readTimeoutMs = request.readTimeoutMs,
                        cancellation = cancellation,
                    ) ?: throw EOFException("Máy chủ đóng kết nối trước khi gửi phản hồi HTTP")
            }

            val conn = requireNotNull(currentConn)
            val response = parsedResponse
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return SingleHopOutcome.Cancelled
            }

            val shouldStreamBody = onHeaders(response.headers)
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return SingleHopOutcome.Cancelled
            }

            if (!shouldStreamBody) {
                val canReuse =
                    !response.serverWantsClose &&
                        !response.isChunked &&
                        response.headers.contentLength != null &&
                        response.headers.contentLength in 0L..MAX_REUSABLE_DRAIN_BYTES
                if (canReuse &&
                    drainFixedBytes(
                        input = conn.input,
                        bytesToDrain = response.headers.contentLength ?: 0L,
                        readTimeoutMs = request.readTimeoutMs,
                        cancellation = cancellation,
                    )
                ) {
                    activeSocketRef.set(null)
                    returnToPool(conn)
                    returnedToPool = true
                }
                return SingleHopOutcome.Completed(headers = response.headers, bytesStreamed = 0L)
            }

            val (streamed, cleanBoundary) =
                streamResponseBody(
                    input = conn.input,
                    headers = response.headers,
                    isChunked = response.isChunked,
                    readTimeoutMs = request.readTimeoutMs,
                    cancellation = cancellation,
                    onChunk = onChunk,
                )

            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                SingleHopOutcome.Cancelled
            } else {
                if (cleanBoundary && !response.serverWantsClose) {
                    activeSocketRef.set(null)
                    returnToPool(conn)
                    returnedToPool = true
                }
                SingleHopOutcome.Completed(headers = response.headers, bytesStreamed = streamed)
            }
        } catch (_: CancellationException) {
            SingleHopOutcome.Cancelled
        } catch (ex: Exception) {
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                SingleHopOutcome.Cancelled
            } else {
                SingleHopOutcome.TransportError(ex.message ?: ex.javaClass.simpleName)
            }
        } finally {
            activeSocketRef.set(null)
            unregisterCancel()
            jobCancelHandle?.dispose()
            if (!returnedToPool) {
                currentConn?.let { closeQuietly(it.socket) }
            }
        }
    }

    private fun buildHttpRequestBytes(
        request: SingleHopRequest,
        requestTarget: String,
        hostHeader: String,
    ): ByteArray {
        val sb = StringBuilder(256)
        sb.append("GET ").append(requestTarget).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(hostHeader).append("\r\n")
        sb.append("Connection: keep-alive\r\n")
        request.headers.forEach { (key, value) ->
            if (!key.equals("Host", ignoreCase = true) && !key.equals("Connection", ignoreCase = true)) {
                sb
                    .append(key)
                    .append(": ")
                    .append(value)
                    .append("\r\n")
            }
        }
        request.rangeHeader?.takeIf { it.isNotBlank() }?.let { range ->
            sb.append("Range: ").append(range).append("\r\n")
        }
        sb.append("\r\n")
        return sb.toString().toByteArray(StandardCharsets.ISO_8859_1)
    }

    private fun borrowPooledSocket(key: PoolKey): PooledSocket? {
        val now = nowMs()
        val stale = mutableListOf<PooledSocket>()
        val selected =
            synchronized(poolLock) {
                val queue = connectionPool[key] ?: return@synchronized null
                var candidate: PooledSocket? = null
                while (queue.isNotEmpty()) {
                    val entry = queue.removeFirst()
                    val expired = now - entry.lastUsedAtMs > KEEP_ALIVE_IDLE_TTL_MS
                    val socketDead =
                        expired ||
                            entry.socket.isClosed ||
                            entry.socket.isInputShutdown ||
                            entry.socket.isOutputShutdown
                    if (socketDead) {
                        stale.add(entry)
                    } else {
                        candidate = entry
                        break
                    }
                }
                if (queue.isEmpty()) {
                    connectionPool.remove(key)
                }
                candidate
            }
        stale.forEach { closeQuietly(it.socket) }
        return selected
    }

    private fun returnToPool(conn: PooledSocket) {
        if (conn.socket.isClosed || conn.socket.isInputShutdown || conn.socket.isOutputShutdown) {
            closeQuietly(conn.socket)
            return
        }
        conn.lastUsedAtMs = nowMs()
        var evicted: PooledSocket? = null
        synchronized(poolLock) {
            val queue = connectionPool.getOrPut(conn.key) { ArrayDeque() }
            if (queue.size >= MAX_POOL_PER_HOST) {
                evicted = queue.removeFirst()
            }
            queue.addLast(conn)
        }
        evicted?.let { closeQuietly(it.socket) }
    }

    private fun resolveAddressesIpv4First(
        host: String,
        cancellation: TransferCancellationToken,
    ): List<InetAddress> {
        hostResolver?.let { resolver ->
            return partitionIpv4First(resolver(host))
        }
        val literalOrLoopback =
            host.equals("localhost", ignoreCase = true) ||
                host.contains(':') ||
                IPV4_LITERAL_REGEX.matches(host)
        if (literalOrLoopback) {
            return partitionIpv4First(InetAddress.getAllByName(host).toList())
        }
        val now = nowMs()
        dnsCache[host]?.let { cached ->
            if (now - cached.cachedAtMs < DNS_CACHE_TTL_MS && cached.addresses.isNotEmpty()) {
                return cached.addresses
            }
        }
        val ipv4Only = queryIpv4ViaAndroidDnsResolver(host, cancellation)
        val resolved =
            if (ipv4Only.isNotEmpty()) {
                ipv4Only
            } else {
                partitionIpv4First(InetAddress.getAllByName(host).toList())
            }
        if (resolved.isNotEmpty()) {
            dnsCache[host] = CachedDnsEntry(addresses = resolved, cachedAtMs = now)
        }
        return resolved
    }

    private fun queryIpv4ViaAndroidDnsResolver(
        host: String,
        cancellation: TransferCancellationToken,
    ): List<InetAddress> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val latch = CountDownLatch(1)
        val answerRef = AtomicReference<List<InetAddress>>(emptyList())
        val signal = CancellationSignal()
        val unregister =
            cancellation.onCancel {
                signal.cancel()
                latch.countDown()
            }
        return try {
            DnsResolver.getInstance().query(
                null,
                host,
                DnsResolver.TYPE_A,
                DnsResolver.FLAG_EMPTY,
                dnsExecutor,
                signal,
                object : DnsResolver.Callback<List<InetAddress>> {
                    override fun onAnswer(
                        answer: List<InetAddress>,
                        rcode: Int,
                    ) {
                        answerRef.set(answer.filterIsInstance<Inet4Address>())
                        latch.countDown()
                    }

                    override fun onError(error: DnsResolver.DnsException) {
                        latch.countDown()
                    }
                },
            )
            latch.await(DNS_TYPE_A_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            answerRef.get()
        } catch (_: Throwable) {
            emptyList()
        } finally {
            signal.cancel()
            unregister()
        }
    }

    private fun openFreshConnection(
        key: PoolKey,
        originalHost: String,
        isHttps: Boolean,
        connectTimeoutMs: Int,
        pollTimeoutMs: Int,
        cancellation: TransferCancellationToken,
        activeSocketRef: AtomicReference<Socket?>,
    ): PooledSocket {
        val addresses = resolveAddressesIpv4First(originalHost, cancellation)
        if (addresses.isEmpty()) {
            throw IOException("Không phân giải được địa chỉ IP cho $originalHost")
        }
        val budgetMs = connectTimeoutMs.toLong().coerceAtLeast(1_000L)
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        var connectedRaw: Socket? = null
        var lastError: IOException? = null

        for (address in addresses) {
            if (cancellation.isCancelled) {
                throw CancellationException("Transfer cancelled during connect")
            }
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs <= 0L) break
            val attemptTimeoutMs = minOf(PER_IP_CONNECT_TIMEOUT_MS.toLong(), remainingMs).toInt().coerceAtLeast(1)
            val candidate = Socket()
            activeSocketRef.set(candidate)
            try {
                candidate.tcpNoDelay = true
                runCatching { candidate.receiveBufferSize = SOCKET_RECEIVE_BUFFER_BYTES }
                candidate.connect(InetSocketAddress(address, key.port), attemptTimeoutMs)
                connectedRaw = candidate
                break
            } catch (io: IOException) {
                lastError = io
                activeSocketRef.set(null)
                closeQuietly(candidate)
            }
        }

        val tcpSocket =
            connectedRaw ?: throw (lastError ?: SocketTimeoutException("Hết thời gian kết nối tới $originalHost"))

        val finalSocket: Socket =
            if (isHttps) {
                try {
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    val sslSocket = factory.createSocket(tcpSocket, originalHost, key.port, true) as SSLSocket
                    activeSocketRef.set(sslSocket)
                    if (!isIpLiteral(originalHost)) {
                        val params = sslSocket.sslParameters
                        params.serverNames = listOf(SNIHostName(originalHost))
                        sslSocket.sslParameters = params
                    }
                    sslSocket.soTimeout = pollTimeoutMs
                    sslSocket.startHandshake()
                    val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
                    val verified = verifier.verify(originalHost, sslSocket.session)
                    if (!verified) {
                        throw SSLPeerUnverifiedException("Chứng chỉ TLS không khớp tên miền $originalHost")
                    }
                    sslSocket
                } catch (err: Throwable) {
                    activeSocketRef.set(null)
                    closeQuietly(tcpSocket)
                    throw err
                }
            } else {
                tcpSocket.soTimeout = pollTimeoutMs
                tcpSocket
            }

        return PooledSocket(
            key = key,
            socket = finalSocket,
            input = BufferedInputStream(finalSocket.getInputStream(), STREAM_BUFFER_BYTES),
            output = finalSocket.getOutputStream(),
            lastUsedAtMs = nowMs(),
        )
    }

    private suspend fun parseStatusAndHeaders(
        input: BufferedInputStream,
        readTimeoutMs: Int,
        cancellation: TransferCancellationToken,
    ): ParsedHttpResponse? {
        while (true) {
            val statusLine = readNonEmptyStatusLine(input, readTimeoutMs, cancellation) ?: return null
            val firstSpace = statusLine.indexOf(' ')
            if (firstSpace <= 0) throw IOException("Phản hồi HTTP không hợp lệ: $statusLine")
            val version = statusLine.substring(0, firstSpace).trim().uppercase(Locale.US)
            val rest = statusLine.substring(firstSpace + 1).trimStart()
            val codeEnd = rest.indexOf(' ').let { if (it < 0) rest.length else it }
            val statusCode =
                rest.substring(0, codeEnd).toIntOrNull()
                    ?: throw IOException("Mã trạng thái HTTP không hợp lệ: $statusLine")

            val headerMap = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLineWithTimeout(input, readTimeoutMs, cancellation) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headerMap[name] =
                        if (headerMap.containsKey(name) && name == "transfer-encoding") {
                            "${headerMap[name]}, $value"
                        } else {
                            value
                        }
                }
            }
            if (statusCode in 100..199) {
                continue
            }

            val headers =
                SingleHopHeaders(
                    statusCode = statusCode,
                    location = headerMap["location"],
                    contentRange = headerMap["content-range"],
                    contentLength = headerMap["content-length"]?.toLongOrNull()?.takeIf { it >= 0L },
                )
            val isChunked = headerMap["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val serverWantsClose =
                (headerMap["connection"]?.contains("close", ignoreCase = true) == true) ||
                    version == "HTTP/1.0"
            return ParsedHttpResponse(
                headers = headers,
                serverWantsClose = serverWantsClose,
                isChunked = isChunked,
            )
        }
    }

    private suspend fun readNonEmptyStatusLine(
        input: BufferedInputStream,
        readTimeoutMs: Int,
        cancellation: TransferCancellationToken,
    ): String? {
        while (true) {
            val line = readAsciiLineWithTimeout(input, readTimeoutMs, cancellation) ?: return null
            if (line.isNotEmpty()) return line
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(StandardCharsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.ISO_8859_1)
            }
            baos.write(b)
            prev = b
        }
    }

    private suspend fun drainFixedBytes(
        input: BufferedInputStream,
        bytesToDrain: Long,
        readTimeoutMs: Int,
        cancellation: TransferCancellationToken,
    ): Boolean {
        if (bytesToDrain <= 0L) return true
        val discard = ByteArray(minOf(bytesToDrain, 4096L).toInt())
        var remaining = bytesToDrain
        while (remaining > 0L) {
            val toRead = minOf(discard.size.toLong(), remaining).toInt()
            val n = readWithIdleTimeout(input, discard, 0, toRead, readTimeoutMs, cancellation)
            if (n <= 0) return false
            remaining -= n
        }
        return true
    }

    private suspend fun streamResponseBody(
        input: BufferedInputStream,
        headers: SingleHopHeaders,
        isChunked: Boolean,
        readTimeoutMs: Int,
        cancellation: TransferCancellationToken,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): Pair<Long, Boolean> {
        var streamed = 0L
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        if (isChunked) {
            while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
                val sizeLine =
                    readAsciiLineWithTimeout(input, readTimeoutMs, cancellation)
                        ?: return streamed to false
                val hexSize = sizeLine.substringBefore(';').trim()
                val chunkSize =
                    hexSize.toLongOrNull(16)
                        ?: throw IOException("Kích thước chunk HTTP không hợp lệ: $sizeLine")
                if (chunkSize == 0L) {
                    while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
                        val trailer = readAsciiLineWithTimeout(input, readTimeoutMs, cancellation)
                        if (trailer.isNullOrEmpty()) break
                    }
                    return streamed to true
                }
                var remainingInChunk = chunkSize
                while (remainingInChunk > 0L && !cancellation.isCancelled && currentCoroutineContext().isActive) {
                    val toRead = minOf(buffer.size.toLong(), remainingInChunk).toInt()
                    val n = readWithIdleTimeout(input, buffer, 0, toRead, readTimeoutMs, cancellation)
                    if (n == -1) return streamed to false
                    if (n == 0) continue
                    onChunk(buffer, n)
                    streamed += n
                    remainingInChunk -= n
                }
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    return streamed to false
                }
                // Consume trailing CRLF terminating the chunk body
                readAsciiLineWithTimeout(input, readTimeoutMs, cancellation) ?: return streamed to false
            }
            return streamed to false
        }

        val expectedLength = headers.contentLength
        if (expectedLength != null) {
            if (expectedLength == 0L) return 0L to true
            var remaining = expectedLength
            while (remaining > 0L && !cancellation.isCancelled && currentCoroutineContext().isActive) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val n = readWithIdleTimeout(input, buffer, 0, toRead, readTimeoutMs, cancellation)
                if (n == -1) return streamed to false
                if (n == 0) continue
                onChunk(buffer, n)
                streamed += n
                remaining -= n
            }
            return streamed to (remaining == 0L && !cancellation.isCancelled)
        }

        // Unframed HTTP body: EOF terminates response (cannot reuse socket)
        while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
            val n = readWithIdleTimeout(input, buffer, 0, buffer.size, readTimeoutMs, cancellation)
            if (n == -1) break
            if (n == 0) continue
            onChunk(buffer, n)
            streamed += n
        }
        return streamed to false
    }

    private suspend fun readAsciiLineWithTimeout(
        input: BufferedInputStream,
        readTimeoutMs: Int,
        cancellation: TransferCancellationToken,
    ): String? {
        var idleReadMs = 0L
        while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
            val startNs = System.nanoTime()
            try {
                return readAsciiLine(input)
            } catch (timeout: SocketTimeoutException) {
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    throw CancellationException("Transfer cancelled during header/chunk line read")
                }
                idleReadMs += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)
                if (idleReadMs >= readTimeoutMs.toLong()) throw timeout
            }
        }
        return null
    }

    private suspend fun readWithIdleTimeout(
        input: BufferedInputStream,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        readTimeoutMs: Int,
        cancellation: TransferCancellationToken,
    ): Int {
        var idleReadMs = 0L
        while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
            val startNs = System.nanoTime()
            try {
                return input.read(buffer, offset, length)
            } catch (timeout: SocketTimeoutException) {
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    throw CancellationException("Transfer cancelled during socket read")
                }
                idleReadMs += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)
                if (idleReadMs >= readTimeoutMs.toLong()) throw timeout
            }
        }
        return -1
    }

    private fun partitionIpv4First(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val ipv4 = ArrayList<InetAddress>(addresses.size)
        val ipv6 = ArrayList<InetAddress>(addresses.size)
        for (addr in addresses) {
            when (addr) {
                is Inet4Address -> ipv4.add(addr)
                is Inet6Address -> ipv6.add(addr)
                else -> ipv4.add(addr)
            }
        }
        if (ipv6.isEmpty()) return ipv4
        if (ipv4.isEmpty()) return ipv6
        return ArrayList<InetAddress>(addresses.size).apply {
            addAll(ipv4)
            addAll(ipv6)
        }
    }

    private fun isIpLiteral(host: String): Boolean = host.contains(':') || IPV4_LITERAL_REGEX.matches(host)

    private fun closeQuietly(socket: Socket?) {
        if (socket != null) {
            runCatching { socket.close() }
        }
    }
}

/**
 * Thin Android OS filesystem & hardware SHA-256 adapter behind [ModelPackStoragePort] (ADR-0008).
 */
class AndroidModelPackStorageAdapter(
    private val storageDir: File,
    private val freeStorageBytesProvider: () -> Long = {
        val target = if (storageDir.exists()) storageDir else storageDir.parentFile ?: storageDir
        runCatching { target.usableSpace }.getOrDefault(0L)
    },
) : ModelPackStoragePort {
    constructor(context: Context) : this(
        storageDir = File(context.filesDir, MODEL_PACKS_STORAGE_SUBDIR),
        freeStorageBytesProvider = {
            try {
                StatFs(context.filesDir.absolutePath).availableBytes
            } catch (_: Throwable) {
                0L
            }
        },
    )

    override fun freeStorageBytes(): Long = freeStorageBytesProvider().coerceAtLeast(0L)

    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan {
        val installedIds = mutableSetOf<String>()
        val partialBytes = mutableMapOf<String, Long>()
        for (descriptor in descriptors) {
            if (installedFilePath(descriptor) != null) {
                installedIds.add(descriptor.id)
            } else {
                val partLen = partFileSize(descriptor)
                if (partLen > 0L) {
                    partialBytes[descriptor.id] = partLen
                }
            }
        }
        return ModelPackDiskScan(
            installedPackIds = installedIds,
            partialBytesByPackId = partialBytes,
        )
    }

    override fun partFileSize(descriptor: ModelPackDescriptor): Long {
        if (descriptor.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
            return sumStagedDirectoryBytes(descriptor)
        }
        val part = partFile(descriptor)
        return if (part.isFile) part.length().coerceAtLeast(0L) else 0L
    }

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? =
        when (descriptor.archiveFormat) {
            ModelPackArchiveFormat.SINGLE_FILE -> {
                val target = installedFile(descriptor)
                if (target.isFile && target.length() > 0L) target.absolutePath else null
            }
            ModelPackArchiveFormat.ZIP_ARCHIVE,
            ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
            -> installedDirectoryPath(descriptor)
        }

    override fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? {
        if (!descriptor.isDirectoryPack) return null
        val dir = installedFile(descriptor)
        if (!dir.isDirectory) return null
        val markerSha = readVerifiedArchiveSha256(dir) ?: return null
        val expectedSha = descriptor.checksumSha256.trim()
        if (expectedSha.isEmpty() || !markerSha.equals(expectedSha, ignoreCase = true)) {
            return null
        }
        if (descriptor.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
            val manifestFile = File(dir, SpeechPackManifest.MANIFEST_FILE_NAME)
            if (!manifestFile.isFile || manifestFile.length() <= 0L) {
                return null
            }
        }
        return dir.absolutePath
    }

    override fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): PartFileWriter {
        storageDir.mkdirs()
        return openRandomAccessWriter(targetFile = partFile(descriptor), startOffset = startOffset)
    }

    override fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean,
        cancellation: TransferCancellationToken,
    ): String? {
        if (cancellation.isCancelled) return null
        if (!fromPartFile && descriptor.isDirectoryPack) {
            val dir = installedFile(descriptor)
            if (!dir.isDirectory) return null
            return readVerifiedArchiveSha256(dir)
        }
        val target = if (fromPartFile) partFile(descriptor) else installedFile(descriptor)
        return computeFileSha256Hex(target, cancellation)
    }

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String {
        storageDir.mkdirs()
        return when (descriptor.archiveFormat) {
            ModelPackArchiveFormat.SINGLE_FILE -> {
                val source = partFile(descriptor)
                val target = installedFile(descriptor)
                atomicMoveReplacing(source = source, target = target)
                target.absolutePath
            }
            ModelPackArchiveFormat.ZIP_ARCHIVE -> commitZipArchivePart(descriptor)
            ModelPackArchiveFormat.MULTI_FILE_MANIFEST ->
                throw UnsupportedOperationException(
                    "Use atomicCommitStagedDirectory for MULTI_FILE_MANIFEST packs",
                )
        }
    }

    override fun stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): Long {
        val target = resolveSafeStagedFile(descriptor, relativePath)
        return if (target.isFile && !Files.isSymbolicLink(target.toPath())) {
            target.length().coerceAtLeast(0L)
        } else {
            0L
        }
    }

    override fun openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Long,
    ): PartFileWriter {
        val stagingRoot = multiFileStagingDir(descriptor)
        storageDir.mkdirs()
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) {
            throw IOException("Unable to create multi-file staging directory: ${stagingRoot.absolutePath}")
        }
        val target = resolveSafeStagedFile(descriptor, relativePath)
        val parentDir = target.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Unable to create staged parent directory: ${parentDir.absolutePath}")
        }
        if (Files.isSymbolicLink(target.toPath())) {
            throw SecurityException("Refusing to write through symbolic link: $relativePath")
        }
        // Re-verify canonical containment after parent directory creation.
        val stagingCanonical = stagingRoot.canonicalFile
        val targetCanonical = target.canonicalFile
        if (!targetCanonical.path.startsWith(stagingCanonical.path + File.separator)) {
            throw SecurityException("Staged path escaped staging root: $relativePath")
        }
        return openRandomAccessWriter(targetFile = targetCanonical, startOffset = startOffset)
    }

    override fun computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken,
    ): String? {
        if (cancellation.isCancelled) return null
        val target = resolveSafeStagedFile(descriptor, relativePath)
        if (!target.isFile || Files.isSymbolicLink(target.toPath())) return null
        return computeFileSha256Hex(target, cancellation)
    }

    override fun atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String,
    ): String {
        storageDir.mkdirs()
        val normalizedSha = verifiedBundleSha256.trim().lowercase(Locale.US)
        if (!isValidSha256Hex(normalizedSha)) {
            throw IllegalArgumentException("Invalid verified bundle SHA-256 digest: $verifiedBundleSha256")
        }
        val staging = multiFileStagingDir(descriptor)
        if (!staging.isDirectory) {
            throw IOException("Missing multi-file staging directory: ${staging.absolutePath}")
        }
        if (descriptor.remoteFiles.isEmpty()) {
            throw IllegalArgumentException("Descriptor ${descriptor.id} declares zero remoteFiles")
        }
        for (remoteFile in descriptor.remoteFiles) {
            val stagedFile = resolveSafeStagedFile(descriptor, remoteFile.relativePath)
            if (!stagedFile.isFile || Files.isSymbolicLink(stagedFile.toPath())) {
                throw IOException("Missing staged file '${remoteFile.relativePath}' for pack ${descriptor.id}")
            }
            if (remoteFile.sizeBytes > 0L && stagedFile.length() != remoteFile.sizeBytes) {
                throw IOException(
                    "Staged file '${remoteFile.relativePath}' size mismatch: " +
                        "${stagedFile.length()} != ${remoteFile.sizeBytes}",
                )
            }
        }
        val manifestFile = File(staging, SpeechPackManifest.MANIFEST_FILE_NAME)
        val markerFile = File(staging, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
        val requiresManifest =
            manifestJson.isNotBlank() ||
                descriptor.speechManifest != null ||
                ModelPackCatalog.isSpeechPack(descriptor)
        if (requiresManifest && manifestJson.isBlank()) {
            throw IllegalArgumentException("Missing manifest.json payload for pack ${descriptor.id}")
        }
        try {
            if (manifestJson.isNotBlank()) {
                FileOutputStream(manifestFile).use { out ->
                    out.write(manifestJson.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
            }
            FileOutputStream(markerFile).use { out ->
                out.write(normalizedSha.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            val target = installedFile(descriptor)
            val backup = backupDir(descriptor)
            swapDirectoryAtomically(staging = staging, target = target, backup = backup)
            return target.absolutePath
        } catch (error: Throwable) {
            runCatching { markerFile.delete() }
            runCatching { manifestFile.delete() }
            throw error
        }
    }

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) {
        if (deleteInstalled) {
            runCatching { installedFile(descriptor).deleteRecursively() }
            runCatching { stagingDir(descriptor).deleteRecursively() }
            runCatching { backupDir(descriptor).deleteRecursively() }
        }
        if (deletePart) {
            runCatching { partFile(descriptor).deleteRecursively() }
            runCatching { stagingDir(descriptor).deleteRecursively() }
            runCatching { multiFileStagingDir(descriptor).deleteRecursively() }
        }
    }

    override fun deleteObsoletePackFiles(localFileName: String) {
        val clean = localFileName.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || '/' in clean || '\\' in clean) {
            return
        }
        val canonicalRoot = runCatching { storageDir.canonicalFile }.getOrNull() ?: return
        val canonicalPrefix = canonicalRoot.path + File.separator
        val obsoleteCandidates =
            listOf(
                clean,
                "$clean.litertlm",
                "$clean.part",
                "$clean.staging",
                "$clean.extracting",
            )
        for (relative in obsoleteCandidates) {
            val candidate = runCatching { File(canonicalRoot, relative).canonicalFile }.getOrNull() ?: continue
            if (!candidate.path.startsWith(canonicalPrefix)) continue
            runCatching { candidate.deleteRecursively() }
        }
    }

    private fun installedFile(descriptor: ModelPackDescriptor): File = File(storageDir, descriptor.localFileName)

    private fun partFile(descriptor: ModelPackDescriptor): File = File(storageDir, "${descriptor.localFileName}.part")

    private fun stagingDir(descriptor: ModelPackDescriptor): File =
        File(storageDir, "${descriptor.localFileName}.extracting")

    private fun multiFileStagingDir(descriptor: ModelPackDescriptor): File =
        File(storageDir, "${descriptor.localFileName}.staging")

    private fun backupDir(descriptor: ModelPackDescriptor): File =
        File(storageDir, "${descriptor.localFileName}.replacing")

    private fun openRandomAccessWriter(
        targetFile: File,
        startOffset: Long,
    ): PartFileWriter {
        val clampedStart = startOffset.coerceAtLeast(0L)
        val raf = RandomAccessFile(targetFile, "rw")
        try {
            raf.setLength(clampedStart)
            raf.seek(clampedStart)
        } catch (ex: Throwable) {
            runCatching { raf.close() }
            throw ex
        }
        return object : PartFileWriter {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) {
                raf.write(bytes, offset, length)
            }

            override fun sync() {
                raf.fd.sync()
            }

            override fun close() {
                raf.close()
            }
        }
    }

    private fun resolveSafeStagedFile(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): File {
        if (relativePath.isEmpty() ||
            relativePath.isBlank() ||
            relativePath.startsWith("/") ||
            relativePath.endsWith("/") ||
            relativePath.contains('\\') ||
            relativePath.contains('\u0000') ||
            relativePath.contains(':')
        ) {
            throw SecurityException("Unsafe staged relativePath rejected: $relativePath")
        }
        val segments = relativePath.split('/')
        for (segment in segments) {
            if (segment.isEmpty() ||
                segment == "." ||
                segment == ".." ||
                segment == ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE ||
                segment == SpeechPackManifest.MANIFEST_FILE_NAME
            ) {
                throw SecurityException("Unsafe staged path segment rejected: $relativePath")
            }
        }
        val stagingRoot = multiFileStagingDir(descriptor).canonicalFile
        val stagingPrefix = stagingRoot.path + File.separator
        val candidate = File(stagingRoot, relativePath).canonicalFile
        if (!candidate.path.startsWith(stagingPrefix)) {
            throw SecurityException("Staged canonical path escaped staging root: $relativePath")
        }
        if (candidate.name == ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE ||
            candidate.name == SpeechPackManifest.MANIFEST_FILE_NAME
        ) {
            throw SecurityException("Reserved staged filename rejected: $relativePath")
        }
        return candidate
    }

    private fun sumStagedDirectoryBytes(descriptor: ModelPackDescriptor): Long {
        val staging = multiFileStagingDir(descriptor)
        if (!staging.isDirectory) return 0L
        var total = 0L
        staging.walkTopDown().forEach { entry ->
            if (entry.isFile &&
                !Files.isSymbolicLink(entry.toPath()) &&
                entry.name != ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE &&
                entry.name != SpeechPackManifest.MANIFEST_FILE_NAME
            ) {
                total += entry.length().coerceAtLeast(0L)
            }
        }
        return if (descriptor.sizeBytes > 0L) {
            total.coerceIn(0L, descriptor.sizeBytes)
        } else {
            total.coerceAtLeast(0L)
        }
    }

    private fun readVerifiedArchiveSha256(directory: File): String? {
        val marker = File(directory, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
        if (!marker.isFile) return null
        val text =
            runCatching {
                marker.readText(Charsets.UTF_8).trim().lowercase(Locale.US)
            }.getOrNull() ?: return null
        return text.takeIf { isValidSha256Hex(it) }
    }

    private fun isValidSha256Hex(value: String): Boolean =
        value.length == 64 && value.all { ch -> ch in '0'..'9' || ch in 'a'..'f' }

    private fun computeFileSha256Hex(
        target: File,
        cancellation: TransferCancellationToken = TransferCancellationToken(),
    ): String? {
        if (cancellation.isCancelled || !target.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(target).use { input ->
            while (true) {
                if (cancellation.isCancelled) return null
                val read = input.read(buffer)
                if (read == -1) break
                if (read > 0) {
                    digest.update(buffer, 0, read)
                }
            }
        }
        if (cancellation.isCancelled) return null
        return digest.digest().joinToString("") { byte -> "%02x".format(Locale.US, byte) }
    }

    private fun commitZipArchivePart(descriptor: ModelPackDescriptor): String {
        val source = partFile(descriptor)
        if (!source.isFile || source.length() <= 0L) {
            throw IOException("Missing part file: ${source.absolutePath}")
        }
        val partSha256 =
            computeFileSha256Hex(source)
                ?: throw IOException("Unable to hash archive part file: ${source.absolutePath}")

        val staging = stagingDir(descriptor)
        staging.deleteRecursively()
        if (!staging.mkdirs()) {
            throw IOException("Unable to create archive staging directory: ${staging.absolutePath}")
        }

        try {
            val baseExpectedBytes = (descriptor.extractedSizeBytes ?: descriptor.sizeBytes).coerceAtLeast(0L)
            val doubledLimit =
                if (baseExpectedBytes > Long.MAX_VALUE / 2L) Long.MAX_VALUE else baseExpectedBytes * 2L
            val maxUncompressedBytes = maxOf(doubledLimit, MIN_ZIP_UNCOMPRESSED_LIMIT_BYTES)
            extractZipSafely(
                archiveFile = source,
                stagingDir = staging,
                maxUncompressedBytes = maxUncompressedBytes,
            )
            val markerFile = File(staging, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
            FileOutputStream(markerFile).use { out ->
                out.write(partSha256.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            val target = installedFile(descriptor)
            val backup = backupDir(descriptor)
            swapDirectoryAtomically(staging = staging, target = target, backup = backup)
            runCatching { source.delete() }
            return target.absolutePath
        } catch (error: Throwable) {
            runCatching { staging.deleteRecursively() }
            throw error
        }
    }

    private fun extractZipSafely(
        archiveFile: File,
        stagingDir: File,
        maxUncompressedBytes: Long,
    ) {
        // Validate EOCD + Central Directory up front so truncated or non-ZIP payloads fail closed.
        ZipFile(archiveFile).use { zipFile ->
            val declaredEntries = zipFile.size()
            if (declaredEntries <= 0) {
                throw IllegalArgumentException("ZIP archive contains no entries: ${archiveFile.name}")
            }
            if (declaredEntries > MAX_ZIP_ARCHIVE_ENTRIES) {
                throw SecurityException(
                    "ZIP archive entry count ($declaredEntries) exceeded safety limit ($MAX_ZIP_ARCHIVE_ENTRIES)",
                )
            }
        }

        val stagingCanonical = stagingDir.canonicalFile
        val stagingPrefix = stagingCanonical.path + File.separator
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var entryCount = 0
        var extractedFiles = 0
        var totalUncompressedBytes = 0L

        ZipInputStream(FileInputStream(archiveFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount += 1
                if (entryCount > MAX_ZIP_ARCHIVE_ENTRIES) {
                    throw SecurityException(
                        "ZIP archive entry count exceeded safety limit ($MAX_ZIP_ARCHIVE_ENTRIES)",
                    )
                }
                val rawName = entry.name
                val normalizedName = rawName.replace('\\', '/')
                if (normalizedName.isBlank() ||
                    normalizedName.startsWith("/") ||
                    normalizedName.contains(":") ||
                    normalizedName.contains('\u0000') ||
                    normalizedName.split('/').any { segment -> segment == ".." }
                ) {
                    throw SecurityException("Zip-slip entry rejected: $rawName")
                }

                val destFile = File(stagingCanonical, normalizedName)
                val destCanonical = destFile.canonicalFile
                val isInsideStaging =
                    destCanonical.path == stagingCanonical.path ||
                        destCanonical.path.startsWith(stagingPrefix)
                if (!isInsideStaging) {
                    throw SecurityException("Zip-slip canonical path escaped staging dir: $rawName")
                }
                if (destCanonical.name == ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE ||
                    normalizedName.split('/').any { segment ->
                        segment == ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE
                    }
                ) {
                    throw SecurityException("Reserved marker file entry rejected: $rawName")
                }

                if (entry.isDirectory) {
                    if (!destCanonical.exists() && !destCanonical.mkdirs()) {
                        throw IOException("Failed to create archive directory: ${destCanonical.absolutePath}")
                    }
                } else {
                    val parentDir = destCanonical.parentFile
                    if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                        throw IOException("Failed to create parent directory: ${parentDir.absolutePath}")
                    }
                    if (Files.isSymbolicLink(destCanonical.toPath())) {
                        throw SecurityException("Symlink entry rejected during archive extraction: $rawName")
                    }
                    FileOutputStream(destCanonical).use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read == -1) break
                            if (read > 0) {
                                totalUncompressedBytes += read.toLong()
                                if (totalUncompressedBytes > maxUncompressedBytes) {
                                    throw SecurityException(
                                        "ZIP archive uncompressed size exceeded safety limit " +
                                            "($maxUncompressedBytes bytes)",
                                    )
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    extractedFiles += 1
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (extractedFiles <= 0) {
            throw IllegalArgumentException("ZIP archive contained zero extractable files: ${archiveFile.name}")
        }
    }

    private fun swapDirectoryAtomically(
        staging: File,
        target: File,
        backup: File,
    ) {
        var movedOldToBackup = false
        if (target.exists()) {
            backup.deleteRecursively()
            movePath(source = target, target = backup)
            movedOldToBackup = true
        }
        try {
            movePath(source = staging, target = target)
        } catch (error: Throwable) {
            if (movedOldToBackup && backup.exists() && !target.exists()) {
                runCatching { movePath(source = backup, target = target) }
            }
            throw error
        }
        if (movedOldToBackup) {
            runCatching { backup.deleteRecursively() }
        }
    }

    private fun movePath(
        source: File,
        target: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to standard same-volume rename.
        } catch (_: UnsupportedOperationException) {
            // Fall through to standard same-volume rename.
        }
        Files.move(source.toPath(), target.toPath())
    }

    private fun atomicMoveReplacing(
        source: File,
        target: File,
    ) {
        if (!source.isFile) {
            throw IOException("Missing part file: ${source.absolutePath}")
        }
        // minSdk = 26 guarantees java.nio.file.Files.move availability on all supported Android devices.
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to non-atomic REPLACE_EXISTING move without deleting target first.
        } catch (_: UnsupportedOperationException) {
            // Fall through to non-atomic REPLACE_EXISTING move without deleting target first.
        }
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}

/**
 * Thin Android benchmark & hardware capability adapter behind [ModelPackBenchmarkPort] (ADR-0008).
 */
class AndroidModelPackBenchmarkAdapter(
    private val deviceProbe: () -> DeviceCapabilities?,
    private val benchmarkRunner: suspend (modelFile: File, packId: String) -> OfflineBenchmarkMetrics?,
) : ModelPackBenchmarkPort {
    constructor(
        deviceProbe: AndroidDeviceCapabilityProbe,
        benchmarkRunner: suspend (modelFile: File, packId: String) -> OfflineBenchmarkMetrics?,
    ) : this(
        deviceProbe = {
            try {
                deviceProbe.probe()
            } catch (_: Throwable) {
                null
            }
        },
        benchmarkRunner = benchmarkRunner,
    )

    override fun probeDeviceCapabilities(): DeviceCapabilities? = runCatching { deviceProbe() }.getOrNull()

    override suspend fun runBenchmark(
        packId: String,
        installedFilePath: String,
        cancellation: TransferCancellationToken,
    ): OfflineBenchmarkMetrics? {
        if (cancellation.isCancelled) return null
        val file = File(installedFilePath)
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            benchmarkRunner(file, packId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }
}
