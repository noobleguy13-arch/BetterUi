// BetterUI Core: safe copies of user-picked files. GPL-3.0-or-later.
package app.betterui.island

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Imports of wallpapers, AOD media and backgrounds.
 *
 * - Every import writes to its own temp file (never a shared name), then renames it over the
 *   target in one step, so two imports at once can't mix their bytes and a failed one never
 *   leaves a half-written file where the app reads it.
 * - Imports to the same target are serialized; the last one to finish wins whole.
 * - Videos have a size limit and a free-space check, both before and while copying (a provider
 *   may not report the size, or report it wrong).
 */
object SafeImport {
    /** Largest video we take: about 3 minutes of 1080p or 40 s of 4K at typical phone bitrates. */
    const val MAX_VIDEO_BYTES = 256L * 1024 * 1024
    /** Room left on the device after an import. */
    private const val FREE_MARGIN = 64L * 1024 * 1024

    enum class Result { OK, TOO_LARGE, NO_SPACE, FAILED }

    class TooLarge : java.io.IOException()

    private val locks = ConcurrentHashMap<String, Any>()

    private fun lockFor(target: File) = locks.getOrPut(target.absolutePath) { Any() }

    /** The size the provider reports for [uri], or null when it doesn't say. */
    fun sizeOf(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()?.takeIf { it >= 0 }

    /** User-friendly line for a failed [Result] of a video. */
    fun message(result: Result, maxBytes: Long = MAX_VIDEO_BYTES) = when (result) {
        Result.TOO_LARGE -> tr(R.string.that_video_is_too_large_max, maxBytes / (1024 * 1024))
        Result.NO_SPACE -> tr(R.string.not_enough_free_storage_for_that)
        else -> tr(R.string.couldnt_use_that_video)
    }

    /** Copies a picked video into [target], within [maxBytes]. */
    fun copyVideo(context: Context, uri: Uri, target: File, maxBytes: Long = MAX_VIDEO_BYTES): Result {
        val declared = sizeOf(context, uri)
        if (declared != null && declared > maxBytes) return Result.TOO_LARGE
        if (declared != null && target.parentFile!!.usableSpace < declared + FREE_MARGIN) return Result.NO_SPACE
        return write(target) { out ->
            val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("no stream")
            input.use { copyLimited(it, out, maxBytes) }
        }
    }

    /** Copies [input] into [target], within [maxBytes]. */
    fun copyStream(input: InputStream, target: File, maxBytes: Long = MAX_VIDEO_BYTES): Result =
        write(target) { out -> copyLimited(input, out, maxBytes) }

    /**
     * Writes [target] through a unique temp file in the same folder, then renames it into place.
     * The caller's [body] fills the stream; throwing aborts and deletes the temp file.
     */
    fun write(target: File, body: (OutputStream) -> Unit): Result = synchronized(lockFor(target)) {
        val dir = target.parentFile ?: return Result.FAILED
        val tmp = try {
            File.createTempFile(target.name + ".", ".part", dir)
        } catch (e: java.io.IOException) {
            return Result.FAILED
        }
        try {
            tmp.outputStream().use { out ->
                body(out)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                // Some filesystems won't rename over an existing file.
                target.delete()
                if (!tmp.renameTo(target)) return Result.FAILED
            }
            Result.OK
        } catch (e: TooLarge) {
            Result.TOO_LARGE
        } catch (e: java.io.IOException) {
            if (dir.usableSpace < FREE_MARGIN) Result.NO_SPACE else Result.FAILED
        } catch (e: RuntimeException) {
            Result.FAILED
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun copyLimited(input: InputStream, out: OutputStream, maxBytes: Long) {
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw TooLarge()
            out.write(buf, 0, n)
        }
    }

    /** Leftover temp files from an import the process died in. */
    fun cleanStale(context: Context) {
        runCatching {
            context.filesDir.listFiles { f -> f.name.endsWith(".part") || f.name == "super_wallpaper.tmp" }
                ?.filter { System.currentTimeMillis() - it.lastModified() > 60 * 60 * 1000L || it.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
        }
    }
}
