package dev.patrickgold.florisboard.ime.translation

import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import org.json.JSONObject

/**
 * Moves the translation and report settings in and out of a JSON file.
 *
 * The settings live in a jetpref datastore keyed by application id, so
 * changing the id, reinstalling, or moving to another phone starts from
 * defaults — and retyping an API key on a phone keyboard is miserable. This
 * is also the only way to carry settings across a rename.
 *
 * The API key and SMTP password are written in plain text. That is
 * deliberate: the file goes to the user's own Downloads folder and the
 * export would be useless for its one purpose without them. The UI says so
 * before writing.
 *
 * Access goes through the typed properties rather than raw keys: there is no
 * generic get-by-key on the datastore, and the typed path keeps the export
 * honest when a preference is renamed.
 */
object ConfigTransfer {

    private const val FORMAT = "gugu.config.v1"

    /** The typed tree; `by` is how every other class in this package reaches it. */
    private val prefs by FlorisPreferenceStore

    fun export(): JSONObject {
        val p = prefs
        return JSONObject().apply {
            put("format", FORMAT)
            put("exportedAt", System.currentTimeMillis())
            put("translation", JSONObject().apply {
                put("enabled", p.translation.enabled.get())
                put("apiKey", p.translation.apiKey.get())
                put("baseUrl", p.translation.baseUrl.get())
                put("model", p.translation.model.get())
            })
            put("report", JSONObject().apply {
                put("emailTo", p.teacher.emailTo.get())
                put("smtpHost", p.teacher.smtpHost.get())
                put("smtpPort", p.teacher.smtpPort.get())
                put("smtpUser", p.teacher.smtpUser.get())
                put("smtpPassword", p.teacher.smtpPassword.get())
                put("wordThreshold", p.teacher.reportWordThreshold.get())
            })
        }
    }

    /**
     * Applies a previously exported file. Returns how many settings were
     * changed; throws with a message fit for the user when the file is not
     * one of ours.
     */
    suspend fun import(json: JSONObject): Int {
        val format = json.optString("format")
        require(format == FORMAT) {
            if (format.isBlank()) "这不是咕咕输入法的配置文件" else "配置文件版本不对：$format"
        }
        val p = prefs
        var changed = 0

        json.optJSONObject("translation")?.let { t ->
            t.optStringOrNull("apiKey")?.let { p.translation.apiKey.set(it); changed++ }
            t.optStringOrNull("baseUrl")?.let { p.translation.baseUrl.set(it); changed++ }
            t.optStringOrNull("model")?.let { p.translation.model.set(it); changed++ }
            if (t.has("enabled")) { p.translation.enabled.set(t.optBoolean("enabled")); changed++ }
        }
        json.optJSONObject("report")?.let { r ->
            r.optStringOrNull("emailTo")?.let { p.teacher.emailTo.set(it); changed++ }
            r.optStringOrNull("smtpHost")?.let { p.teacher.smtpHost.set(it); changed++ }
            r.optStringOrNull("smtpUser")?.let { p.teacher.smtpUser.set(it); changed++ }
            r.optStringOrNull("smtpPassword")?.let { p.teacher.smtpPassword.set(it); changed++ }
            if (r.has("smtpPort")) { p.teacher.smtpPort.set(r.optInt("smtpPort")); changed++ }
            if (r.has("wordThreshold")) { p.teacher.reportWordThreshold.set(r.optInt("wordThreshold")); changed++ }
        }

        require(changed > 0) { "文件里没有可导入的设置" }
        return changed
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) optString(key) else null
}

/**
 * Writes the export into the shared Downloads collection.
 *
 * Uses MediaStore rather than a filesystem path: scoped storage means a
 * path write fails silently on recent Android, and the file has to be
 * reachable from a file manager or cloud client for the user to keep it.
 */
object ConfigFiles {
    fun exportToDownloads(context: android.content.Context): String {
        val json = ConfigTransfer.export()
        val name = "gugu-config-" +
            java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) +
            ".json"
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("无法在下载目录创建文件")
        resolver.openOutputStream(uri)?.use { it.write(json.toString(2).toByteArray()) }
            ?: error("无法写入文件")
        return name
    }
}
