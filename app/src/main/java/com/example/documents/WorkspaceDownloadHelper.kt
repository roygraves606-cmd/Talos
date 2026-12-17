package com.example.documents

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipFile

data class DownloadedExportResult(
    val relativePath: String,
    val fileName: String,
    val displayLocation: String,
    val uri: Uri,
    val mimeType: String,
    val sizeBytes: Long,
    val exportedAtMs: Long = System.currentTimeMillis()
)

enum class OpenFileOutcome {
    OPENED,
    NO_VIEWER_APP,
    FAILED
}

data class OpenFileResult(
    val outcome: OpenFileOutcome,
    val message: String? = null
)

object WorkspaceDownloadHelper {

    private val KNOWN_REPLACEABLE_DOC_EXTENSIONS = setOf(
        "xls", "xlsx", "doc", "docx", "ppt", "pptx", "pdf", "csv",
        "txt", "bin", "zip", "json", "md", "xml", "html", "rtf", "odt", "ods", "odp"
    )

    fun ensureOutputExtension(rawPath: String, expectedExt: String): String {
        val extLower = expectedExt.lowercase().removePrefix(".")
        val trimmed = rawPath.trim().trimStart('/', '\\')
        if (trimmed.isEmpty()) return "documents/output.$extLower"
        val lastSlash = trimmed.lastIndexOf('/')
        val dirPrefix = if (lastSlash >= 0) trimmed.substring(0, lastSlash + 1) else ""
        val filePart = if (lastSlash >= 0) trimmed.substring(lastSlash + 1) else trimmed
        if (filePart.isEmpty()) return "${dirPrefix}output.$extLower"
        val dotIdx = filePart.lastIndexOf('.')
        if (dotIdx <= 0) return "$dirPrefix$filePart.$extLower"
        val currentExt = filePart.substring(dotIdx + 1).lowercase()
        return when {
            currentExt == extLower -> trimmed
            currentExt in KNOWN_REPLACEABLE_DOC_EXTENSIONS -> "$dirPrefix${filePart.substring(0, dotIdx)}.$extLower"
            else -> "$trimmed.$extLower"
        }
    }

    fun mimeTypeForFileName(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "pdf" -> "application/pdf"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "xls" -> "application/vnd.ms-excel"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "doc" -> "application/msword"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppt" -> "application/vnd.ms-powerpoint"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "html", "htm" -> "text/html"
            "xml" -> "application/xml"
            "md", "txt", "py", "kt", "java", "js", "ts", "log", "sql", "yaml", "yml" -> "text/plain"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    /**
     * Inspects magic bytes and OOXML archive entries so files downloaded or opened
     * always keep their real format extension (e.g., .pdf, .docx, .xlsx, .pptx).
     */
    fun detectActualExtensionFromContent(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() < 4L) return null
        val header = ByteArray(16)
        val readCount = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        if (readCount < 4) return null

        // %PDF-
        if (readCount >= 5 &&
            header[0] == 0x25.toByte() &&
            header[1] == 0x50.toByte() &&
            header[2] == 0x44.toByte() &&
            header[3] == 0x46.toByte() &&
            header[4] == 0x2D.toByte()
        ) {
            return "pdf"
        }

        // PNG
        if (readCount >= 8 &&
            header[0] == 0x89.toByte() &&
            header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() &&
            header[3] == 0x47.toByte()
        ) {
            return "png"
        }

        // JPEG
        if (header[0] == 0xFF.toByte() &&
            header[1] == 0xD8.toByte() &&
            header[2] == 0xFF.toByte()
        ) {
            return "jpg"
        }

        // ZIP / OOXML container (PK\x03\x04 or PK\x05\x06)
        if (header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            ((header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) ||
                (header[2] == 0x05.toByte() && header[3] == 0x06.toByte()))
        ) {
            val ooxmlExt = runCatching {
                ZipFile(file).use { zip ->
                    when {
                        zip.getEntry("word/document.xml") != null -> "docx"
                        zip.getEntry("xl/workbook.xml") != null -> "xlsx"
                        zip.getEntry("ppt/presentation.xml") != null -> "pptx"
                        else -> null
                    }
                }
            }.getOrNull()
            if (ooxmlExt != null) return ooxmlExt
        }

        return null
    }

    /**
     * Ensures the saved file name has the true extension matching the file's actual binary/content format.
     */
    fun normalizeDownloadFileName(rawName: String, sourceFile: File): String {
        val cleaned = rawName.trim().ifBlank { "localmind_export" }
        val dotIdx = cleaned.lastIndexOf('.')
        val stem = if (dotIdx > 0) cleaned.substring(0, dotIdx) else cleaned
        val currentExt = if (dotIdx > 0) cleaned.substring(dotIdx + 1).lowercase() else ""

        val detectedExt = detectActualExtensionFromContent(sourceFile)
        if (detectedExt != null) {
            if (currentExt == detectedExt) return cleaned
            if (detectedExt == "jpg" && currentExt == "jpeg") return cleaned
            return "$stem.$detectedExt"
        }

        if (currentExt.isEmpty()) {
            val textPrefix = runCatching {
                sourceFile.inputStream().use { ins ->
                    val buf = ByteArray(256)
                    val len = ins.read(buf)
                    if (len <= 0) "" else String(buf, 0, len, Charsets.UTF_8).trimStart()
                }
            }.getOrDefault("")
            if (textPrefix.startsWith("{") || textPrefix.startsWith("[")) {
                return "$cleaned.json"
            }
            if (textPrefix.isNotEmpty() && textPrefix.all { ch -> ch == '\n' || ch == '\r' || ch == '\t' || ch.code >= 32 }) {
                return "$cleaned.txt"
            }
        }
        return cleaned
    }

    /**
     * Returns a MIME type suitable for MediaStore.Downloads ContentValues ONLY when the device's
     * MimeTypeMap agrees bidirectionally with the extension. Omitting MIME_TYPE when MimeTypeMap
     * maps elsewhere (e.g., .csv, .md, .py, .json, or OOXML on OEM ROMs) stops MediaProvider
     * from appending .txt, .bin, or .zip to DISPLAY_NAME.
     */
    private fun mediaStoreMimeType(fileName: String): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return null
        val mimeMap = MimeTypeMap.getSingleton()
        val sysMime = mimeMap.getMimeTypeFromExtension(ext)?.takeIf { it.isNotBlank() } ?: return null
        val reverseExt = mimeMap.getExtensionFromMimeType(sysMime)?.lowercase()
        return if (reverseExt == null || reverseExt == ext) sysMime else null
    }

    /**
     * Ranks deliverables so the richest formatted report (PDF -> Word -> Excel -> PowerPoint -> CSV -> text)
     * is chosen first when auto-opening a batch of generated files.
     */
    fun documentOpenPriority(pathOrName: String): Int {
        return when (pathOrName.substringAfterLast('.', "").lowercase()) {
            "pdf" -> 0
            "docx" -> 1
            "xlsx" -> 2
            "pptx" -> 3
            "csv" -> 4
            "html", "htm" -> 5
            "md", "txt" -> 6
            else -> 7
        }
    }

    fun isDeliverableExtension(ext: String): Boolean {
        return ext.lowercase() in setOf(
            "pdf", "docx", "doc", "xlsx", "xls", "pptx", "ppt", "csv", "txt", "md", "json", "html", "py"
        )
    }

    fun downloadToDeviceDownloads(
        context: Context,
        sourceFile: File,
        relativePath: String = sourceFile.name
    ): Result<DownloadedExportResult> = runCatching {
        require(sourceFile.exists() && sourceFile.isFile) {
            "Generated file not found: ${sourceFile.name}"
        }
        val safeName = normalizeDownloadFileName(sourceFile.name, sourceFile)
        val mimeType = mimeTypeForFileName(safeName)
        val sizeBytes = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaSaved = writeViaMediaStoreDownloads(context, sourceFile, safeName)
            if (mediaSaved != null) {
                val (mediaUri, savedName) = mediaSaved
                return@runCatching DownloadedExportResult(
                    relativePath = relativePath,
                    fileName = savedName,
                    displayLocation = "Downloads/LocalMind/$savedName",
                    uri = mediaUri,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes
                )
            }
        }

        // Fallback for API < 29 or environments where MediaStore insert/extension preservation is unavailable
        val baseDownloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        val targetDir = File(baseDownloads, "LocalMind").apply { mkdirs() }
        val targetFile = uniqueDestinationFile(targetDir, safeName)
        sourceFile.inputStream().use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        val providerUri = resolveFileProviderUri(context, targetFile) ?: Uri.fromFile(targetFile)
        val displayLoc = "Downloads/LocalMind/${targetFile.name}"
        DownloadedExportResult(
            relativePath = relativePath,
            fileName = targetFile.name,
            displayLocation = displayLoc,
            uri = providerUri,
            mimeType = mimeType,
            sizeBytes = targetFile.length()
        )
    }

    private fun writeViaMediaStoreDownloads(
        context: Context,
        sourceFile: File,
        fileName: String
    ): Pair<Uri, String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver ?: return null
        val expectedExt = fileName.substringAfterLast('.', "").lowercase()
        val safeMediaMime = mediaStoreMimeType(fileName)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            if (safeMediaMime != null) {
                put(MediaStore.Downloads.MIME_TYPE, safeMediaMime)
            }
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LocalMind")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val insertedUri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
            val outStream = resolver.openOutputStream(insertedUri)
            if (outStream == null) {
                runCatching { resolver.delete(insertedUri, null, null) }
                return null
            }
            outStream.use { out ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            }
            val publishValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)

            var actualName = queryDisplayName(context, insertedUri) ?: fileName
            val actualExt = actualName.substringAfterLast('.', "").lowercase()
            if (expectedExt.isNotEmpty() && actualExt != expectedExt) {
                // Attempt an explicit DISPLAY_NAME correction if MediaProvider appended .bin/.txt/.zip
                runCatching {
                    val renameValues = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    }
                    resolver.update(insertedUri, renameValues, null, null)
                }
                actualName = queryDisplayName(context, insertedUri) ?: actualName
                val retriedExt = actualName.substringAfterLast('.', "").lowercase()
                if (retriedExt != expectedExt) {
                    // Do not leave a corrupted/mis-typed file behind; let caller fall back cleanly
                    runCatching { resolver.delete(insertedUri, null, null) }
                    return null
                }
            }
            insertedUri to actualName
        } catch (_: Throwable) {
            runCatching { resolver.delete(insertedUri, null, null) }
            null
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    fun resolveFileProviderUri(context: Context, file: File): Uri? {
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }

    fun buildViewIntent(uri: Uri, mimeType: String): Intent {
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openExportedFile(
        context: Context,
        uri: Uri,
        mimeType: String,
        fileName: String,
        fallbackFile: File? = null,
        launcher: (Context, Intent) -> Unit = { ctx, intent -> ctx.startActivity(intent) }
    ): OpenFileResult {
        val candidateUris = buildList {
            add(uri)
            if (fallbackFile != null && fallbackFile.exists()) {
                resolveFileProviderUri(context, fallbackFile)?.let { fpUri ->
                    if (fpUri != uri) add(fpUri)
                }
            }
        }

        var hadNoViewer = false
        var lastError: Throwable? = null

        for (candidate in candidateUris) {
            val viewIntent = buildViewIntent(candidate, mimeType)
            try {
                launcher(context, viewIntent)
                return OpenFileResult(OpenFileOutcome.OPENED)
            } catch (_: ActivityNotFoundException) {
                hadNoViewer = true
            } catch (e: SecurityException) {
                lastError = e
            } catch (e: Exception) {
                lastError = e
            }
        }

        if (hadNoViewer) {
            val ext = fileName.substringAfterLast('.', "this").lowercase()
            return OpenFileResult(
                outcome = OpenFileOutcome.NO_VIEWER_APP,
                message = "Saved $fileName to Downloads/LocalMind, but no viewer app is installed for .$ext files."
            )
        }

        return OpenFileResult(
            outcome = OpenFileOutcome.FAILED,
            message = lastError?.message ?: "Unable to open $fileName."
        )
    }

    private fun uniqueDestinationFile(dir: File, fileName: String): File {
        val direct = File(dir, fileName)
        if (!direct.exists()) return direct
        val dotIdx = fileName.lastIndexOf('.')
        val stem = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        for (i in 1..999) {
            val candidate = File(dir, "$stem ($i)$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
    }
}
