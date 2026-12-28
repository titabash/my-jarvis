package dev.aurapilot.link

import java.io.IOException
import org.json.JSONObject

/** The Muse's own files. A picture must go there: inside a command's result its bytes would only be characters to the Muse. */
internal class Files(private val session: LinkSession) {
    /** Saves [jpeg] over whatever is at [path] and returns where it really is. */
    fun save(path: String, jpeg: ByteArray): String {
        val answer = session.request("POST", "/fs/upload", body(path, jpeg), listOf("Content-Type" to "multipart/form-data; boundary=$BOUNDARY"), 64 * 1024)
        try {
            val status = answer.status()
            if (status !in 200..299) throw IOException("HTTP $status")
            val told = runCatching { JSONObject(answer.readAll().toString(Charsets.UTF_8)) }.getOrNull()
            return told?.optString("path").orEmpty().ifEmpty { path }
        } finally { session.release(answer) }
    }

    /** The bytes of the file at [path], at most [limit]. */
    fun read(path: String, limit: Int): ByteArray {
        val answer = session.request("GET", rawPath(path), ByteArray(0), emptyList(), limit)
        try {
            val status = answer.status()
            if (status !in 200..299) throw IOException(if (status == 404) "no such file" else "HTTP $status")
            return answer.readAll()
        } finally { session.release(answer) }
    }

    companion object {
        /** As Meta's gadgets ask for a file: without leading slashes, and escaped but for the slashes. */
        internal fun rawPath(path: String): String {
            val name = path.trimStart('/')
            require(name.isNotEmpty() && !name.endsWith('/') && name.length <= 400 && name.none { it.isISOControl() } && name.split('/').none { it == ".." }) { "that path names no file" }
            return "/fs/raw/" + name.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        }
        private const val BOUNDARY = "aura-pilot-7c1d9e52b0"
        internal fun body(path: String, jpeg: ByteArray): ByteArray {
            fun field(name: String, value: String) = "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
            val head = field("path", path) + field("overwrite", "true") +
                "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${path.substringAfterLast('/')}\"\r\nContent-Type: image/jpeg\r\n\r\n"
            return head.toByteArray() + jpeg + "\r\n--$BOUNDARY--\r\n".toByteArray()
        }
    }
}
