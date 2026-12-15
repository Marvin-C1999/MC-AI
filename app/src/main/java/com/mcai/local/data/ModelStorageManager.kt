package com.mcai.local.data

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class DeviceRamStatus(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val lowMemory: Boolean
)

class ModelStorageManager(private val context: Context) {

    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    fun getDeviceRamStatus(): DeviceRamStatus {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return DeviceRamStatus(
            totalRamBytes = info.totalMem,
            availableRamBytes = info.availMem,
            lowMemory = info.lowMemory
        )
    }

    suspend fun listLocalModels(): List<ModelFileInfo> = withContext(Dispatchers.IO) {
        val files = modelsDir.listFiles { file ->
            file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
        } ?: emptyArray()

        files.sortedByDescending { it.lastModified() }.map { file ->
            ModelFileInfo(
                id = file.absolutePath,
                displayName = file.name,
                filePath = file.absolutePath,
                sizeBytes = file.length(),
                quantizationTag = inferQuantizationTag(file.name),
                isManagedCopy = true
            )
        }
    }

    suspend fun importGgufFromUri(
        uri: Uri,
        onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit
    ): Result<ModelFileInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val (rawName, totalSize) = queryUriNameAndSize(uri)
            val safeName = sanitizeFilename(rawName)
            require(safeName.endsWith(".gguf", ignoreCase = true)) {
                "Selected file ($safeName) does not have a .gguf extension."
            }

            val targetFile = resolveUniqueTargetFile(safeName)
            val tempFile = File(modelsDir, "${targetFile.name}.importing")

            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val header = ByteArray(4)
                    val headerRead = input.read(header)
                    require(
                        headerRead == 4 &&
                            header[0] == 'G'.code.toByte() &&
                            header[1] == 'G'.code.toByte() &&
                            header[2] == 'U'.code.toByte() &&
                            header[3] == 'F'.code.toByte()
                    ) {
                        "Invalid file header: missing GGUF magic bytes."
                    }

                    FileOutputStream(tempFile).use { output ->
                        output.write(header, 0, 4)
                        val buffer = ByteArray(1024 * 1024) // 1 MB copy buffer
                        var copied = 4L
                        onProgress(copied, totalSize)

                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            onProgress(copied, totalSize)
                        }
                        output.fd.sync()
                    }
                } ?: error("Unable to open input stream for selected file.")

                if (targetFile.exists()) targetFile.delete()
                check(tempFile.renameTo(targetFile)) { "Failed to finalize imported GGUF file." }

                ModelFileInfo(
                    id = targetFile.absolutePath,
                    displayName = targetFile.name,
                    filePath = targetFile.absolutePath,
                    sizeBytes = targetFile.length(),
                    quantizationTag = inferQuantizationTag(targetFile.name),
                    isManagedCopy = true
                )
            } catch (t: Throwable) {
                if (tempFile.exists()) tempFile.delete()
                throw t
            }
        }
    }

    suspend fun inspectDirectPath(path: String): Result<ModelFileInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path.trim())
            require(file.exists() && file.isFile && file.canRead()) {
                "Cannot read file at $path. Use Import GGUF if scoped storage blocks direct access."
            }
            file.inputStream().use { stream ->
                val header = ByteArray(4)
                val read = stream.read(header)
                require(
                    read == 4 &&
                        header[0] == 'G'.code.toByte() &&
                        header[1] == 'G'.code.toByte() &&
                        header[2] == 'U'.code.toByte() &&
                        header[3] == 'F'.code.toByte()
                ) {
                    "File is not a valid GGUF binary."
                }
            }
            ModelFileInfo(
                id = file.absolutePath,
                displayName = file.name,
                filePath = file.absolutePath,
                sizeBytes = file.length(),
                quantizationTag = inferQuantizationTag(file.name),
                isManagedCopy = false
            )
        }
    }

    suspend fun deleteManagedModel(model: ModelFileInfo): Boolean = withContext(Dispatchers.IO) {
        if (!model.isManagedCopy) return@withContext false
        val file = File(model.filePath)
        file.exists() && file.delete()
    }

    private fun queryUriNameAndSize(uri: Uri): Pair<String, Long> {
        var name = "model_${System.currentTimeMillis()}.gguf"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) {
                    cursor.getString(nameIdx)?.let { name = it }
                }
                if (sizeIdx >= 0) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun sanitizeFilename(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun resolveUniqueTargetFile(filename: String): File {
        val candidate = File(modelsDir, filename)
        if (!candidate.exists()) return candidate
        val stem = filename.removeSuffix(".gguf").removeSuffix(".GGUF")
        return File(modelsDir, "${stem}_${System.currentTimeMillis()}.gguf")
    }

    companion object {
        private val QUANT_REGEX = Regex(
            "(IQ[1-4]_[A-Z]+|Q[2-8]_[01K](?:_[SML])?|F16|BF16)",
            RegexOption.IGNORE_CASE
        )

        fun inferQuantizationTag(filename: String): String {
            return QUANT_REGEX.find(filename)?.value?.uppercase() ?: "GGUF"
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return "%.1f KB".format(kb)
            val mb = kb / 1024.0
            if (mb < 1024) return "%.1f MB".format(mb)
            val gb = mb / 1024.0
            return "%.2f GB".format(gb)
        }
    }
}
