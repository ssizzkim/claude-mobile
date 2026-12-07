package com.ssizz.iclouddrive

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.OutputStream

/**
 * 웹 페이지가 조각(chunk)으로 보내는 파일을 `다운로드` 폴더에 바로 이어 쓴다.
 * 파일 전체를 메모리에 올리지 않으므로 큰 파일도 저장할 수 있다.
 * 모든 메서드는 같은 작업 스레드 하나에서만 호출해야 한다.
 */
class DownloadSink(private val resolver: ContentResolver) {

    class Session(val uri: Uri, val name: String, val mime: String, val out: OutputStream)

    private val sessions = HashMap<String, Session>()

    fun begin(id: String, rawName: String, rawMime: String): Session {
        abort(id)
        val mime = rawMime.substringBefore(';').trim().ifBlank { mimeFromName(rawName) }
        val name = sanitizeFileName(
            rawName.ifBlank {
                "download" + (MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { ".$it" } ?: "")
            },
        )
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("저장 위치를 만들 수 없습니다")
        val out = try {
            requireNotNull(resolver.openOutputStream(uri)) { "파일을 열 수 없습니다" }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return Session(uri, name, mime, out).also { sessions[id] = it }
    }

    fun append(id: String, bytes: ByteArray) {
        val s = sessions[id] ?: error("저장이 시작되지 않았습니다")
        try {
            s.out.write(bytes)
        } catch (e: Exception) {
            abort(id)
            throw e
        }
    }

    fun finish(id: String): Session {
        val s = sessions.remove(id) ?: error("저장이 시작되지 않았습니다")
        s.out.close()
        val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        resolver.update(s.uri, values, null, null)
        return s
    }

    fun abort(id: String) {
        val s = sessions.remove(id) ?: return
        runCatching { s.out.close() }
        runCatching { resolver.delete(s.uri, null, null) }
    }

    companion object {
        fun mimeFromName(name: String): String =
            MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
    }
}

fun sanitizeFileName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifBlank { "download" }
