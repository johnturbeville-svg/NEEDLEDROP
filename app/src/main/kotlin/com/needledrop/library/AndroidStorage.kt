package com.needledrop.library

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.FileInputStream
import java.security.MessageDigest

/** Walks a SAF tree with DocumentsContract child queries (much faster than DocumentFile on big libraries). */
class AndroidDocumentTree(private val resolver: ContentResolver, private val treeUri: Uri) : DocumentTree {
    override fun walk(): Sequence<DocEntry> = sequence {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val stack = ArrayDeque(listOf(rootId to ""))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        while (stack.isNotEmpty()) {
            val (docId, prefix) = stack.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val found = mutableListOf<DocEntry>()
            resolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        stack.addLast(id to rel)
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        found += DocEntry(uri.toString(), rel, if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
                    }
                }
            }
            yieldAll(found)
        }
    }

    companion object {
        /** Null when the tree is not reachable right now (e.g. USB drive or SD card removed). */
        fun openIfAvailable(context: Context, treeUri: String): DocumentTree? {
            val uri = Uri.parse(treeUri)
            return try {
                val rootDoc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
                context.contentResolver.query(rootDoc, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                    ?.use { if (it.moveToFirst()) AndroidDocumentTree(context.contentResolver, uri) else null }
            } catch (_: Exception) {
                null
            }
        }

        /** "primary:Music" is internal storage; anything else is a removable volume (microSD or USB). */
        fun kindAndName(context: Context, treeUri: String): Pair<SourceKind, String> {
            val docId = DocumentsContract.getTreeDocumentId(Uri.parse(treeUri))
            val volume = docId.substringBefore(':')
            val folder = docId.substringAfter(':', "").ifEmpty { "/" }
            if (volume.equals("primary", ignoreCase = true)) return SourceKind.FOLDER to folder
            val sm = context.getSystemService(StorageManager::class.java)
            val desc = sm.storageVolumes.firstOrNull { it.uuid.equals(volume, ignoreCase = true) }?.getDescription(context)
            return SourceKind.REMOVABLE to "${desc ?: volume}: $folder"
        }
    }
}

class AndroidFileAccess(private val context: Context) : FileAccess {
    private val resolver = context.contentResolver

    override fun fingerprint(uri: String): String? = try {
        resolver.openFileDescriptor(Uri.parse(uri), "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { input ->
                val ch = input.channel
                val size = ch.size()
                val md = MessageDigest.getInstance("SHA-1")
                fun hashAt(pos: Long) {
                    val buf = java.nio.ByteBuffer.allocate(CHUNK)
                    ch.position(pos)
                    while (buf.hasRemaining() && ch.read(buf) > 0) Unit
                    buf.flip()
                    md.update(buf)
                }
                hashAt(0)
                if (size > CHUNK) hashAt(maxOf(CHUNK.toLong(), size - CHUNK))
                md.update(size.toString().toByteArray())
                md.digest().joinToString("") { "%02x".format(it) }
            }
        }
    } catch (_: Exception) {
        null
    }

    override fun readTags(uri: String): Tags? = try {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(context, Uri.parse(uri))
            Tags(
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                year = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                    ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE),
                genre = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE),
                durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
            )
        }
    } catch (_: Exception) {
        null
    }

    override fun readText(uri: String): String? = try {
        resolver.openInputStream(Uri.parse(uri))?.use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (_: Exception) {
        null
    }

    override fun openFd(uri: String): Int? = try {
        resolver.openFileDescriptor(Uri.parse(uri), "r")?.detachFd()
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val CHUNK = 64 * 1024
    }
}
