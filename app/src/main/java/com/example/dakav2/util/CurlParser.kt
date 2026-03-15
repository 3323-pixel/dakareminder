package com.example.dakav2.util

import android.content.Context
import java.io.File

object CurlParser {

    private const val CURL_FILE = "curl_command.txt"

    /**
     * 保存 curl 命令到本地文件
     */
    fun saveCurl(context: Context, curl: String) {
        val file = File(context.filesDir, CURL_FILE)
        file.writeText(curl.trim())
    }

    /**
     * 从本地文件读取 curl 命令
     */
    fun readCurl(context: Context): String? {
        val file = File(context.filesDir, CURL_FILE)
        return if (file.exists()) {
            file.readText()
        } else {
            null
        }
    }

    /**
     * 解析 curl 命令，提取 Authorization
     */
    fun parseAuthorization(curl: String): String? {
        // 查找 -H 'Authorization: xxx' 或 -H "Authorization: xxx"
        val authPattern = """-H\s+['"]Authorization:\s*([^'"]+)['"]""".toRegex(RegexOption.IGNORE_CASE)
        val match = authPattern.find(curl)
        return match?.groupValues?.get(1)
    }

    /**
     * 解析 curl 命令，提取 URL
     */
    fun parseUrl(curl: String): String? {
        // 查找 -X GET 'url' 或 'url' (第一个URL)
        val urlPattern = """['"](https?://[^'"]+)['"]""".toRegex()
        val match = urlPattern.find(curl)
        return match?.groupValues?.get(1)
    }

    /**
     * 解析 curl 命令，提取所有 headers
     */
    fun parseHeaders(curl: String): Map<String, String> {
        val headers = mutableMapOf<String, String>()

        // 解析 -H 'key: value' 格式的 headers
        val headerPattern = """-H\s+['"]([^:]+):\s*([^'"]+)['"]""".toRegex(RegexOption.IGNORE_CASE)
        headerPattern.findAll(curl).forEach { match ->
            val key = match.groupValues[1]
            val value = match.groupValues[2]
            // 排除 Accept-Encoding
            if (!key.equals("Accept-Encoding", ignoreCase = true)) {
                headers[key] = value
            }
        }

        return headers
    }

    /**
     * 验证 curl 命令是否有效
     */
    fun isValidCurl(curl: String): Boolean {
        val trimmedCurl = curl.trim()

        // 必须包含 curl 命令
        if (!trimmedCurl.startsWith("curl", ignoreCase = true)) {
            return false
        }

        // 必须包含 URL
        val url = parseUrl(trimmedCurl)
        if (url == null) {
            return false
        }

        // 必须包含 Authorization
        val auth = parseAuthorization(trimmedCurl)
        if (auth == null) {
            return false
        }

        return true
    }
}
