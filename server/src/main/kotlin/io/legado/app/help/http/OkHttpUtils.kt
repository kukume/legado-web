package io.legado.app.help.http

import io.legado.app.exception.NoStackTraceException
import io.legado.app.utils.EncodingDetect
import io.legado.app.utils.GSON
import io.legado.app.utils.Utf8BomUtils
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.internal.http.RealResponseBody
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun OkHttpClient.newCallResponse(
    retry: Int = 0,
    builder: Request.Builder.() -> Unit
): Response {
    val requestBuilder = Request.Builder().tagEngineContext()
    requestBuilder.apply(builder)
    var retriesRemaining = retry.coerceAtLeast(0)
    while (true) {
        val response = newCall(requestBuilder.build()).await()
        if (response.isSuccessful || response.code in 300..399 || retriesRemaining == 0) {
            return response
        }
        response.close()
        retriesRemaining--
    }
}

suspend fun OkHttpClient.newCallResponseBody(
    retry: Int = 0,
    builder: Request.Builder.() -> Unit
): ResponseBody {
    return newCallResponse(retry, builder).body
}

suspend fun OkHttpClient.newCallStrResponse(
    retry: Int = 0,
    builder: Request.Builder.() -> Unit
): StrResponse {
    return newCallResponse(retry, builder).decompressForText().let {
        StrResponse(it, it.body.text())
    }
}

/** 书源自己设置了 Accept-Encoding 时不会自动解压；按文本读取的完整响应在这里解压 */
internal fun Response.decompressForText(): Response {
    if (request.header("Accept-Encoding") == null || headers("Content-Encoding").size != 1 ||
        request.method == "HEAD" || request.header("Range") != null ||
        code == 206 || header("Content-Range") != null
    ) return this
    return decompressResponse(this)
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { block ->

    block.invokeOnCancellation {
        cancel()
    }

    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            block.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            block.resume(response)
        }
    })

}

/** 读进内存的响应（网页、JSON 等）的大小上限 */
const val MAX_BODY_BYTES = 32 * 1024 * 1024

/**
 * 把响应读进内存，超过 [max] 字节时抛出异常并断开连接。地址可以由用户提交、内容由网站决定，
 * 不限制的话一个很大的文件就能耗尽内存
 */
fun ResponseBody.limitedBytes(max: Int = MAX_BODY_BYTES): ByteArray = use {
    fun tooLarge(): Nothing = throw NoStackTraceException("返回的内容过大（最大 ${max / 1024 / 1024}MB）")
    if (contentLength() > max) tooLarge()
    val bytes = byteStream().readNBytes(max + 1)
    if (bytes.size > max) tooLarge()
    bytes
}

fun ResponseBody.text(encode: String? = null): String {
    val responseBytes = Utf8BomUtils.removeUTF8BOM(limitedBytes())
    var charsetName: String? = encode

    charsetName?.let {
        return String(responseBytes, Charset.forName(charsetName))
    }

    //根据http头判断
    contentType()?.charset()?.let { charset ->
        return String(responseBytes, charset)
    }

    // JSON 没有声明编码时按标准就是 UTF-8。不能按网页的 <meta charset> 猜：
    // 书源合集等 JSON 的字符串里常含有 HTML 片段（如 charset=\"utf-8\"），会被误当成编码名
    if (contentType()?.subtype?.contains("json", ignoreCase = true) == true) {
        return String(responseBytes, Charsets.UTF_8)
    }

    //根据内容判断；猜出的编码名无效时按内容检测，不抛异常
    charsetName = EncodingDetect.getHtmlEncode(responseBytes)
    val charset = runCatching { Charset.forName(charsetName) }.getOrNull()
        ?: runCatching { Charset.forName(EncodingDetect.getEncode(responseBytes)) }.getOrDefault(Charsets.UTF_8)
    return String(responseBytes, charset)
}

fun ResponseBody.decompressed(): ResponseBody {
    val contentType = contentType()?.toString()
    if (contentType != "application/zip") {
        return this
    }
    val source = ZipInputStream(byteStream()).apply {
        try {
            nextEntry
        } catch (e: Exception) {
            close()
            throw e
        }
    }.source().buffer()
    return RealResponseBody(null, -1, source)
}

fun Request.Builder.addHeaders(headers: Map<String, String>) {
    headers.forEach {
        addHeader(it.key, it.value)
    }
}

fun Request.Builder.get(url: String, queryMap: Map<String, String>, encoded: Boolean = false) {
    val httpBuilder = url.toHttpUrl().newBuilder()
    queryMap.forEach {
        if (encoded) {
            httpBuilder.addEncodedQueryParameter(it.key, it.value)
        } else {
            httpBuilder.addQueryParameter(it.key, it.value)
        }
    }
    url(httpBuilder.build())
}

fun Request.Builder.get(url: String, encodedQuery: String?) {
    val httpBuilder = url.toHttpUrl().newBuilder()
    httpBuilder.encodedQuery(encodedQuery)
    url(httpBuilder.build())
}

private val formContentType = "application/x-www-form-urlencoded".toMediaType()

fun Request.Builder.postForm(encodedForm: String) {
    post(encodedForm.toRequestBody(formContentType))
}

@Suppress("unused")
fun Request.Builder.postForm(form: Map<String, String>, encoded: Boolean = false) {
    val formBody = FormBody.Builder()
    form.forEach {
        if (encoded) {
            formBody.addEncoded(it.key, it.value)
        } else {
            formBody.add(it.key, it.value)
        }
    }
    post(formBody.build())
}

fun Request.Builder.postMultipart(type: String?, form: Map<String, Any>) {
    val multipartBody = MultipartBody.Builder()
    type?.let {
        multipartBody.setType(type.toMediaType())
    }
    form.forEach {
        when (val value = it.value) {
            is Map<*, *> -> {
                val fileName = value["fileName"] as String
                val file = value["file"]
                val mediaType = (value["contentType"] as? String)?.toMediaType()
                val requestBody = when (file) {
                    is File -> {
                        file.asRequestBody(mediaType)
                    }

                    is ByteArray -> {
                        file.toRequestBody(mediaType)
                    }

                    is String -> {
                        file.toRequestBody(mediaType)
                    }

                    else -> {
                        GSON.toJson(file).toRequestBody(mediaType)
                    }
                }
                multipartBody.addFormDataPart(it.key, fileName, requestBody)
            }

            else -> multipartBody.addFormDataPart(it.key, it.value.toString())
        }
    }
    post(multipartBody.build())
}

fun Request.Builder.postJson(json: String?) {
    json?.let {
        val requestBody = json.toRequestBody("application/json; charset=UTF-8".toMediaType())
        post(requestBody)
    }
}
