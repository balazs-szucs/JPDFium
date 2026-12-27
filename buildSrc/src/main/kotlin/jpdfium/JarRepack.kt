package jpdfium

import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Rewrites [jarFile] with maximum DEFLATE compression (level 9) while preserving
 * entry names, order (sorted by name), and timestamps.
 *
 * Entries for which [store] returns true are re-added uncompressed (STORED).
 * This is used for already-compressed payloads such as `.xz` streams.
 */
fun repackJar(jarFile: File, store: (String) -> Boolean = { false }) {
    if (!jarFile.exists()) return
    val tmp = File(jarFile.parentFile, jarFile.name + ".repack")
    try {
        ZipFile(jarFile).use { zip ->
            ZipOutputStream(tmp.outputStream().buffered()).use { out ->
                out.setLevel(Deflater.BEST_COMPRESSION)
                zip.entries().asSequence().sortedBy { it.name }.forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val copy = ZipEntry(entry.name)
                    copy.time = entry.time
                    if (store(entry.name)) {
                        val crc = CRC32().apply { update(bytes) }
                        copy.method = ZipEntry.STORED
                        copy.size = bytes.size.toLong()
                        copy.compressedSize = bytes.size.toLong()
                        copy.crc = crc.value
                    } else {
                        copy.method = ZipEntry.DEFLATED
                    }
                    out.putNextEntry(copy)
                    out.write(bytes)
                    out.closeEntry()
                }
            }
        }
        tmp.copyTo(jarFile, overwrite = true)
    } finally {
        tmp.delete()
    }
}
