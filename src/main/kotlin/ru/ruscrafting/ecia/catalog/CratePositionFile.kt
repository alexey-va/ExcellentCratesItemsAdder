package ru.ruscrafting.ecia.catalog

import ru.arc.persistence.AtomicFileStore
import java.io.IOException
import java.nio.file.Path
import java.util.logging.Level
import java.util.logging.Logger

/** The final directory sync can fail after rename. Keep the shell if the new position is already visible. */
internal object CratePositionFile {
    @JvmStatic
    @Throws(IOException::class)
    fun write(root: Path, file: Path, limit: Long, content: ByteArray) {
        val store = AtomicFileStore<ByteArray>(root, root.relativize(file), limit, { it }, { it }) {
            check(it.contentEquals(content)) { "Crate edit readback mismatch" }
        }
        try {
            store.write(content)
        } catch (failure: Exception) {
            val committed = try {
                store.loadOrNull()?.contentEquals(content) == true
            } catch (readback: Exception) {
                failure.addSuppressed(readback)
                false
            }
            if (!committed) throw IOException("Cannot save crate positions in $file", failure)
            Logger.getLogger(CrateCatalog::class.java.name).log(Level.WARNING,
                "Crate edit is visible but durability could not be confirmed for $file", failure)
        }
    }
}
