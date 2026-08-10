package com.dakareminder.app.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Server酱推送 API
 * 文档: https://sct.ftqq.com/
 */
object ServerChanApi {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 发送 Server酱通知
     * @param sendKey 用户的 SendKey
     * @param title 通知标题（必填，最长 32 字）
     * @param desp 通知内容（选填，支持 Markdown）
     */
    suspend fun send(sendKey: String, title: String, desp: String = ""): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (sendKey.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("SendKey 不能为空"))
            }

            try {
                val url = "https://sctapi.ftqq.com/${sendKey}.send".toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("title", title.take(32))
                    .addQueryParameter("desp", desp)
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    val body = response.body?.string() ?: ""

                    println("[ServerChanApi] 响应: code=${response.code}, body=$body")

                    if (response.isSuccessful) {
                        Result.success(Unit)
                    } else {
                        Result.failure(RuntimeException("Server酱推送失败: ${response.code} $body"))
                    }
                }
            } catch (e: Exception) {
                println("[ServerChanApi] 推送异常: ${e.message}")
                Result.failure(e)
            }
        }
}
