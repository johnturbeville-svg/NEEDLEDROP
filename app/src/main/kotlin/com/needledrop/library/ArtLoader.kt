package com.needledrop.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.needledrop.domain.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Cover art: the song's embedded picture, else cover/folder/front image in its folder. Small cache by track. */
class ArtLoader(context: Context, private val repo: LibraryRepository) {
    private val resolver = context.contentResolver
    private val cache = LruCache<Long, ImageBitmap>(CACHE_ENTRIES)

    suspend fun load(track: Track): ImageBitmap? = cache.get(track.id) ?: withContext(Dispatchers.IO) {
        try {
            (embedded(track) ?: folder(track))?.asImageBitmap()?.also { cache.put(track.id, it) }
        } catch (e: Exception) {  // missing file, revoked permission, unreadable tags or image: just no art
            null
        }
    }

    private fun embedded(track: Track): Bitmap? = resolver.openFileDescriptor(Uri.parse(track.uri), "r")?.use { pfd ->
        MediaMetadataRetriever().use { mmr ->
            mmr.setDataSource(pfd.fileDescriptor)
            mmr.embeddedPicture
        }
    }?.let { bytes -> decode { opts -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) } }

    private suspend fun folder(track: Track): Bitmap? {
        val (treeUri, relPath) = repo.artLocation(track.id) ?: return null
        val tree = Uri.parse(treeUri)
        var dirId = DocumentsContract.getTreeDocumentId(tree)
        for (segment in relPath.split('/').dropLast(1)) dirId = children(tree, dirId)[segment] ?: return null
        val files = children(tree, dirId)
        val name = folderImage(files.keys.toList()) ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, files.getValue(name))
        return decode { opts -> resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } }
    }

    /** Display name -> document id of the folder's children. */
    private fun children(tree: Uri, dirId: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId), cols, null, null, null)?.use { c ->
            while (c.moveToNext()) c.getString(1)?.let { out[it] = c.getString(0) }
        }
        return out
    }

    /** Reads the size first, then decodes at most ~2x MAX_PX on the long side. */
    private fun decode(read: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return read(BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) })
    }

    companion object {
        const val MAX_PX = 512
        const val CACHE_ENTRIES = 6
        private val NAMES = listOf("cover", "folder", "front")
        private val EXTS = setOf("jpg", "jpeg", "png")

        /** Prefers cover > folder > front; .jpg/.jpeg/.png; any letter case; null if none. */
        fun folderImage(names: List<String>): String? = NAMES.firstNotNullOfOrNull { want ->
            names.firstOrNull { n -> n.substringBeforeLast('.').equals(want, true) && n.substringAfterLast('.', "").lowercase() in EXTS }
        }

        /** Largest power-of-two inSampleSize keeping the long side >= MAX_PX (1 when already small). */
        fun sampleSize(width: Int, height: Int): Int {
            val long = maxOf(width, height)
            var s = 1
            while (long / (s * 2) >= MAX_PX) s *= 2
            return s
        }
    }
}
