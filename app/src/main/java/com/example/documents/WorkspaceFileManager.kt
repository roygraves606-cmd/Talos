package com.example.documents

import android.content.Context
import java.io.File

data class WorkspaceFileInfo(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val extension: String
)

/**
 * Enforces strict path confinement inside filesDir/workspace so neither AI tools
 * nor user inputs can escape the workstation sandbox via path traversal.
 */
class WorkspaceFileManager(context: Context) {

    val rootDir: File = File(context.filesDir, "workspace").apply { mkdirs() }
    private val canonicalRoot: String = rootDir.canonicalPath

    fun resolveSafe(relativePath: String): File {
        val cleaned = relativePath.trim().trimStart('/', '\\')
        val candidate = if (cleaned.isEmpty()) rootDir else File(rootDir, cleaned)
        val canonicalTarget = candidate.canonicalPath
        if (canonicalTarget != canonicalRoot && !canonicalTarget.startsWith(canonicalRoot + File.separator)) {
            throw SecurityException("Access denied: path escapes LocalMind workspace ($relativePath).")
        }
        return candidate
    }

    fun listFiles(relativeDir: String = "", recursive: Boolean = false): List<WorkspaceFileInfo> {
        val dir = resolveSafe(relativeDir)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val sequence = if (recursive) {
            dir.walkTopDown().filter { it != dir }
        } else {
            (dir.listFiles()?.asSequence() ?: emptySequence())
        }
        return sequence
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .map { toInfo(it) }
            .toList()
    }

    fun readText(relativePath: String, maxBytes: Int = 512_000): String {
        val file = resolveSafe(relativePath)
        require(file.exists() && file.isFile) { "File not found: $relativePath" }
        val bytes = file.inputStream().use { it.readNBytes(maxBytes) }
        return String(bytes, Charsets.UTF_8)
    }

    fun writeText(relativePath: String, content: String, overwrite: Boolean = true): WorkspaceFileInfo {
        val file = resolveSafe(relativePath)
        if (file.exists() && !overwrite) {
            throw IllegalStateException("File already exists: $relativePath")
        }
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return toInfo(file)
    }

    fun editReplace(relativePath: String, findText: String, replaceText: String): WorkspaceFileInfo {
        val file = resolveSafe(relativePath)
        require(file.exists() && file.isFile) { "File not found: $relativePath" }
        val existing = file.readText(Charsets.UTF_8)
        require(existing.contains(findText)) { "Target text not found in $relativePath" }
        file.writeText(existing.replace(findText, replaceText), Charsets.UTF_8)
        return toInfo(file)
    }

    fun createFolder(relativePath: String): WorkspaceFileInfo {
        val dir = resolveSafe(relativePath)
        if (!dir.exists()) {
            require(dir.mkdirs()) { "Unable to create folder: $relativePath" }
        }
        return toInfo(dir)
    }

    fun rename(relativePath: String, newRelativePath: String): WorkspaceFileInfo {
        val src = resolveSafe(relativePath)
        val dst = resolveSafe(newRelativePath)
        require(src.exists()) { "Source not found: $relativePath" }
        dst.parentFile?.mkdirs()
        require(src.renameTo(dst)) { "Failed to rename $relativePath to $newRelativePath" }
        return toInfo(dst)
    }

    fun delete(relativePath: String): Boolean {
        val target = resolveSafe(relativePath)
        if (target == rootDir) throw SecurityException("Cannot delete workspace root.")
        return target.deleteRecursively()
    }

    fun searchFiles(query: String, searchContents: Boolean = true): List<WorkspaceFileInfo> {
        val q = query.trim()
        if (q.isEmpty()) return listFiles(recursive = true)
        return rootDir.walkTopDown()
            .filter { it != rootDir }
            .filter { file ->
                if (file.name.contains(q, ignoreCase = true)) return@filter true
                if (searchContents && file.isFile && file.length() < 256_000 && isTextLike(file.extension)) {
                    runCatching { file.readText().contains(q, ignoreCase = true) }.getOrDefault(false)
                } else false
            }
            .map { toInfo(it) }
            .toList()
    }

    private fun isTextLike(ext: String): Boolean = ext.lowercase() in setOf(
        "txt", "md", "csv", "json", "py", "kt", "java", "js", "ts", "xml", "html", "sql", "yaml", "yml", "log"
    )

    private fun toInfo(file: File): WorkspaceFileInfo {
        val rel = file.canonicalPath.removePrefix(canonicalRoot).trimStart(File.separatorChar)
        return WorkspaceFileInfo(
            relativePath = rel,
            name = file.name,
            isDirectory = file.isDirectory,
            sizeBytes = if (file.isFile) file.length() else 0L,
            lastModifiedMs = file.lastModified(),
            extension = file.extension.lowercase()
        )
    }
}
