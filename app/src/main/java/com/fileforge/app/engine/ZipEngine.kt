package com.fileforge.app.engine

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** ZIP archive operations performed entirely on-device using Java's ZIP implementation. */
object ZipEngine {
    fun createZip(context: Context, inputs: List<Uri>, output: Uri) {
        require(inputs.isNotEmpty()) { "Select at least one file to archive." }
        val resolver = context.contentResolver
        resolver.openOutputStream(output, "w")?.use { raw ->
            ZipOutputStream(BufferedOutputStream(raw)).use { zip ->
                inputs.forEachIndexed { index, uri ->
                    val name = safeEntryName(queryDisplayName(resolver, uri) ?: "file_${index + 1}")
                    resolver.openInputStream(uri)?.use { input ->
                        zip.putNextEntry(ZipEntry(uniqueName(name, index)))
                        BufferedInputStream(input).use { it.copyTo(zip) }
                        zip.closeEntry()
                    } ?: throw IOException("Unable to read ${name}.")
                }
            }
        } ?: throw IOException("Unable to create ZIP output.")
    }

    /** Extracts into a user-selected SAF folder; rejects traversal and suspicious entry sizes. */
    fun extractZip(context: Context, archive: Uri, destinationTree: Uri) {
        val root = DocumentFile.fromTreeUri(context, destinationTree)
            ?: throw IOException("Unable to access the selected folder.")
        if (!root.isDirectory || !root.canWrite()) throw IOException("The selected folder is not writable.")
        var totalBytes = 0L
        var entries = 0
        context.contentResolver.openInputStream(archive)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                var entry = zip.nextEntry
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (entry != null) {
                    entries++
                    if (entries > MAX_ENTRIES) throw IOException("Archive contains too many entries.")
                    val normalized = entry.name.replace('\\', '/')
                    if (normalized.startsWith("/") || normalized.split('/').any { it == ".." }) {
                        throw IOException("Unsafe archive path was blocked.")
                    }
                    val parts = normalized.split('/').filter { it.isNotBlank() && it != "." }
                    if (parts.isEmpty()) { zip.closeEntry(); entry = zip.nextEntry; continue }
                    var parent = root
                    for (folder in parts.dropLast(1)) {
                        parent = parent.findFile(folder)?.takeIf { it.isDirectory }
                            ?: parent.createDirectory(folder)
                            ?: throw IOException("Unable to create extraction folder.")
                    }
                    if (entry.isDirectory) {
                        parent.findFile(parts.last()) ?: parent.createDirectory(parts.last())
                    } else {
                        val fileName = parts.last().take(180)
                        val target = parent.createFile("application/octet-stream", fileName)
                            ?: throw IOException("Unable to create $fileName.")
                        context.contentResolver.openOutputStream(target.uri, "w")?.use { out ->
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                totalBytes += count
                                if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                                    target.delete()
                                    throw IOException("Archive exceeds the 1 GB extraction safety limit.")
                                }
                                out.write(buffer, 0, count)
                            }
                        } ?: throw IOException("Unable to write $fileName.")
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } ?: throw IOException("Unable to read ZIP archive.")
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun safeEntryName(value: String): String = value
        .replace('\\', '_').replace('/', '_').replace("..", "_").take(180).ifBlank { "file" }

    private fun uniqueName(name: String, index: Int): String = if (index == 0) name else "${index + 1}_$name"

    private const val MAX_ENTRIES = 10_000
    private const val MAX_UNCOMPRESSED_BYTES = 1L * 1024L * 1024L * 1024L
}
