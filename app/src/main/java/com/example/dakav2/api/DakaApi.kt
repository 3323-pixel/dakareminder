package com.example.dakav2.api

import android.content.Context
import com.example.dakav2.model.SignStatus
import com.example.dakav2.util.CurlParser
import com.example.dakav2.util.SignCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

class DakaApi(private val context: Context) {

    companion object {
        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        private val sharedJson: Json by lazy {
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }
        }
    }

    private val client get() = sharedClient
    private val json get() = sharedJson

    suspend fun getSignStatus(): Result<SignStatus> = withContext(Dispatchers.IO) {
        try {
            // 从本地文件读取 curl 命令
            val curlCommand = CurlParser.readCurl(context)

            if (curlCommand.isNullOrBlank()) {
                println("[DakaApi] 未配置 curl 命令")
                return@withContext Result.failure(IOException("未配置 curl 命令，请在设置中配置"))
            }

            // 解析 curl 命令
            val authorization = CurlParser.parseAuthorization(curlCommand)
            val url = CurlParser.parseUrl(curlCommand) ?: "https://correction.gzsfj.gov.cn/api/localInfo/progress"
            val headers = CurlParser.parseHeaders(curlCommand)

            if (authorization.isNullOrBlank()) {
                println("[DakaApi] curl 命令中未找到 Authorization")
                return@withContext Result.failure(IOException("curl 命令中未找到 Authorization"))
            }

            println("[DakaApi] 使用 curl 文件发起请求")
            println("[DakaApi] URL: $url")
            println("[DakaApi] Authorization: ${authorization.take(20)}...")

            // 构建请求
            val requestBuilder = Request.Builder()
                .url(url)
                .get()

            // 添加解析到的 headers
            headers.forEach { (key, value) ->
                requestBuilder.addHeader(key, value)
            }

            val request = requestBuilder.build()

            val response = client.newCall(request).execute()

            // 打印响应信息
            println("=== [DakaApi] 响应信息 ===")
            println("Response Code: ${response.code}")
            println("Response Message: ${response.message}")

            if (!response.isSuccessful) {
                println("[DakaApi] 请求失败: ${response.code}")
                return@withContext Result.failure(IOException("Unexpected code $response"))
            }

            val responseBodyBytes = response.body?.bytes()
                ?: return@withContext Result.failure(IOException("Empty response body"))

            // 检查是否是 gzip 压缩的
            val responseBody = if (response.header("Content-Encoding")?.contains("gzip", ignoreCase = true) == true) {
                println("[DakaApi] 检测到 gzip 压缩，正在解压...")
                try {
                    GZIPInputStream(ByteArrayInputStream(responseBodyBytes)).bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    println("[DakaApi] gzip 解压失败: ${e.message}")
                    String(responseBodyBytes)
                }
            } else {
                String(responseBodyBytes)
            }

            // 打印响应体
            println("=== [DakaApi] 响应体 ===")
            println(responseBody)

            val signStatus = json.decodeFromString<SignStatus>(responseBody)
            println("[DakaApi] 解析成功: signCount=${signStatus.data.signCount}, allCount=${signStatus.data.allCount}")

            // 更新缓存
            SignCacheManager.init(context)
            SignCacheManager.isNewDay() // 检查是否是新的一天
            SignCacheManager.saveSignCount(signStatus.data.signCount)

            // 根据打卡状态保存时段完成状态
            if (signStatus.data.index0Submit && signStatus.data.signCount > 0) {
                SignCacheManager.savePeriodCompleted(0)
            }
            if (signStatus.data.index1Submit && signStatus.data.signCount > 1) {
                SignCacheManager.savePeriodCompleted(1)
            }
            if (signStatus.data.index2Submit && signStatus.data.signCount > 2) {
                SignCacheManager.savePeriodCompleted(2)
            }

            Result.success(signStatus)
        } catch (e: Exception) {
            println("[DakaApi] 请求异常: ${e.message}")
            e.printStackTrace()
            Result.failure(e)
        }
    }
}
