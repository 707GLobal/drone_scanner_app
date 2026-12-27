package com.global_707.drone_scanner.data.airspace

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/** 用户通过系统文件夹授权选中的目录里的一个 zip 文件候选。 */
data class AirspaceZipDocument(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long?,
)

/**
 * 系统文件选择器按「下载内容 / 文档」等分类展示时，刚复制进去、尚未被媒体库索引的 zip 可能看不到。
 * 让用户用 [android.content.Intent.ACTION_OPEN_DOCUMENT_TREE] 选中 zip 所在的具体文件夹后，
 * 由本应用直接向该文件夹的文档提供方枚举子文件，再列出 .zip 供选择。
 *
 * 注意：这里只做文件枚举和名称/MIME 初筛，包内容是否合法仍由 [PackStore.importZip] 校验。
 */
object AirspaceZipDocuments {
    private val ZIP_MIME_TYPES = setOf(
        "application/zip",
        "application/x-zip",
        "application/x-zip-compressed",
        "application/zip-compressed",
        "multipart/x-zip",
        "application/x-compressed",
        "application/x-compress",
    )

    fun isZipCandidate(name: String, mimeType: String?): Boolean =
        name.endsWith(".zip", ignoreCase = true) || mimeType?.lowercase() in ZIP_MIME_TYPES

    /** 列出已授权目录树的直接子文件中的 zip；按名称排序。调用方应放在 IO 线程。 */
    fun listZipDocuments(context: Context, treeUri: Uri): List<AirspaceZipDocument> {
        val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val result = ArrayList<AirspaceZipDocument>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return emptyList()
            val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
            do {
                val documentId = cursor.getString(idIndex) ?: continue
                val name = cursor.getString(nameIndex) ?: continue
                val mime = cursor.getString(mimeIndex)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                if (!isZipCandidate(name, mime)) continue
                val size = if (cursor.isNull(sizeIndex)) null else cursor.getLong(sizeIndex)
                result.add(
                    AirspaceZipDocument(
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId),
                        name = name,
                        sizeBytes = size,
                    ),
                )
            } while (cursor.moveToNext())
        }
        return result.sortedBy { it.name.lowercase() }
    }
}
