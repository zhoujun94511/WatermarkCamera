package com.workstamp.camera.location

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class HttpResponse(val code: Int, val body: String?) {
    val isOk: Boolean get() = code == HttpURLConnection.HTTP_OK && body != null
}

/** 地址与 IP 定位服务使用的 GET 请求入口；单测可替换为假响应。 */
internal typealias HttpGet = suspend (url: String, headers: Map<String, String>) -> HttpResponse

internal val DefaultHttpGet: HttpGet = { url, headers -> CancellableHttp.get(url, headers) }

/**
 * 可取消的 HTTP GET：
 * HttpURLConnection 的阻塞读取不响应协程取消，单纯 withTimeout 只能等其自然超时；
 * 这里在取消回调中主动 disconnect() 打断阻塞 IO，挂起方立即恢复，上层总超时真正生效。
 */
internal object CancellableHttp {

    const val DEFAULT_CONNECT_TIMEOUT_MS = 3_000
    const val DEFAULT_READ_TIMEOUT_MS = 3_000

    private val defaultExecutor: Executor = Dispatchers.IO.asExecutor()

    private val defaultFactory: (String) -> HttpURLConnection = { url ->
        URL(url).openConnection() as HttpURLConnection
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        connectionFactory: (String) -> HttpURLConnection = defaultFactory,
        executor: Executor = defaultExecutor,
    ): HttpResponse {
        BaiduFaultInjector.intercept(url)?.let { return it }
        return request(url, headers, connectTimeoutMs, readTimeoutMs, connectionFactory, executor)
    }

    private suspend fun request(
        url: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        connectionFactory: (String) -> HttpURLConnection,
        executor: Executor,
    ): HttpResponse = suspendCancellableCoroutine { cont ->
        val conn = try {
            connectionFactory(url).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
        } catch (t: Throwable) {
            cont.resumeWithException(t)
            return@suspendCancellableCoroutine
        }
        cont.invokeOnCancellation { runCatching { conn.disconnect() } }
        executor.execute {
            try {
                val code = conn.responseCode
                val body = if (code == HttpURLConnection.HTTP_OK) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else {
                    null
                }
                if (cont.isActive) cont.resume(HttpResponse(code, body))
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }
}
