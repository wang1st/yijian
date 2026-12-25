/*
 * Copyright (C) 2026 The yijian Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.yijian.core.pinyin

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Ultra-lightweight asynchronous cloud context reranker for long T9/pinyin sentences.
 *
 * Never blocks local 1ms decoding: runs off-thread with a short timeout and silently returns
 * null on any network/config error so offline typing stays 100% unaffected.
 */
object CloudPinyinReranker {
    private const val CONNECT_TIMEOUT_MS = 2_000
    private const val READ_TIMEOUT_MS = 3_000

    /**
     * Queries the configured OpenAI-compatible endpoint for a single context-aware Chinese
     * (or mixed ZH/EN) sentence matching [pinyinHint] / [rawDigits] given [contextBefore].
     */
    fun fetchContextualCandidate(
        baseUrl: String,
        apiKey: String,
        model: String,
        rawDigits: String,
        pinyinHint: String,
        localTopCandidates: List<String>,
        contextBefore: String,
    ): String? {
        val cleanUrl = baseUrl.trimEnd('/')
        if (cleanUrl.isBlank() || apiKey.isBlank() || rawDigits.length < 6) return null

        val prompt = buildString {
            if (contextBefore.isNotBlank()) {
                append("光标前文：").append(contextBefore.takeLast(40)).append('\n')
            }
            append("拼音参考：").append(pinyinHint).append('\n')
            append("九宫格数字：").append(rawDigits).append('\n')
            if (localTopCandidates.isNotEmpty()) {
                append("本地候选：").append(localTopCandidates.take(3).joinToString(" / ")).append('\n')
            }
            append("请给出最符合语境的 1 个中文（可含自然中英混排）候选词/句，不要标点解释，只输出候选本身。")
        }

        val messages = JSONArray()
            .put(
                JSONObject().put("role", "system").put(
                    "content",
                    "你是中文九宫格输入法云候选引擎。根据前文语境、拼音和本地候选，输出最贴切、最自然的单个候选词或短句（允许常见中英混输如 WiFi/Gemini/BIOS）。严禁输出任何解释、引号或多余换行。",
                ),
            )
            .put(JSONObject().put("role", "user").put("content", prompt))

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0.1)
            .put("max_tokens", 48)
            .put("thinking", JSONObject().put("type", "disabled"))

        val conn = (URL("$cleanUrl/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
            doOutput = true
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.use { it.readBytes() }.decodeToString()
            val content = JSONObject(text)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .optString("content", "")
                .trim()
                .trim('"', '“', '”', '「', '」', '。', '\n', '\r')
            if (content.isBlank() || content.length > rawDigits.length + 6) null else content
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
