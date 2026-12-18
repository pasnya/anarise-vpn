package io.github.vyomtunnel.sdk

import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

class ConnectionQuality(context: Context) {
    private val directory = File(context.noBackupFilesDir, "quality")
    private fun sample(link: String) = AtomicFile(File(directory, id(link)))

    data class Sample(val success: Long = 0, val failure: Long = 0, val penalty: Int = 0) {
        val checks get() = success + failure
        val percent get() = if (checks == 0L) -1 else ((success * 100 + checks / 2) / checks).toInt()

        fun add(ok: Boolean) = Sample(success + (if (ok) 1 else 0), failure + (if (ok) 0 else 1),
            (penalty * 3 + (if (ok) 0 else 1000)) / 4)
    }

    fun read(link: String): Sample = runCatching {
        DataInputStream(sample(link).openRead()).use { Sample(it.readLong(), it.readLong(), it.readInt()) }
    }.getOrDefault(Sample())

    // The service runs in its own process and can outlive the server list screen.
    private fun removed(link: String) = File(directory, id(link) + ".removed")
    fun forget(link: String) {
        directory.mkdirs()
        removed(link).createNewFile()
        sample(link).delete()
    }
    fun allow(link: String) { removed(link).delete() }
    fun available(link: String) = !removed(link).exists()

    fun record(link: String, ok: Boolean) {
        if (!available(link)) return
        runCatching {
            val next = read(link).add(ok)
            val file = sample(link)
            val out = file.startWrite()
            try {
                DataOutputStream(out).apply {
                    writeLong(next.success)
                    writeLong(next.failure)
                    writeInt(next.penalty)
                    flush()
                }
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
            }
        }
    }

    companion object {
        fun id(link: String) = MessageDigest.getInstance("SHA-256").digest(link.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
