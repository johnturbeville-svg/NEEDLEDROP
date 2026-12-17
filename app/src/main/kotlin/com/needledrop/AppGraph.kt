package com.needledrop

import android.content.Context
import androidx.room.Room
import com.needledrop.engine.NativeEngine
import com.needledrop.library.AndroidDocumentTree
import com.needledrop.library.AndroidFileAccess
import com.needledrop.library.LibraryDb
import com.needledrop.library.LibraryRepository

/** Process-wide singletons (manual DI). */
class AppGraph private constructor(context: Context) {
    private val app = context.applicationContext

    val db: LibraryDb = Room.databaseBuilder(app, LibraryDb::class.java, "library.db").build()

    val library = LibraryRepository(
        db = db,
        trees = { AndroidDocumentTree.openIfAvailable(app, it) },
        files = AndroidFileAccess(app),
        analyzer = { fd, ext -> NativeEngine.analyzeFast(fd, ext) },
    )

    companion object {
        @Volatile private var instance: AppGraph? = null
        fun get(context: Context): AppGraph =
            instance ?: synchronized(this) { instance ?: AppGraph(context).also { instance = it } }
    }
}
