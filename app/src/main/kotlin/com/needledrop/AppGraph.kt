package com.needledrop

import android.content.Context
import androidx.room.Room
import com.needledrop.engine.NativeEngine
import com.needledrop.library.AndroidDocumentTree
import com.needledrop.library.AndroidFileAccess
import com.needledrop.library.LibraryDb
import com.needledrop.library.MIGRATION_1_2
import com.needledrop.library.MIGRATION_2_3
import com.needledrop.library.MIGRATION_3_4
import com.needledrop.library.LibraryRepository
import com.needledrop.playback.PartyController
import com.needledrop.playback.PrefsSettingsStore

/** Process-wide singletons (manual DI). */
class AppGraph private constructor(context: Context) {
    private val app = context.applicationContext

    val db: LibraryDb = Room.databaseBuilder(app, LibraryDb::class.java, "library.db").addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()

    val files = AndroidFileAccess(app)

    val library = LibraryRepository(
        db = db,
        trees = { AndroidDocumentTree.openIfAvailable(app, it) },
        files = files,
        analyzer = { fd, ext -> NativeEngine.analyzeFast(fd, ext) },
        fullAnalyzer = { fd, ext -> NativeEngine.analyzeFull(fd, ext) },
    )

    val settings = PrefsSettingsStore(app)

    val party: PartyController by lazy { PartyController(app, library, files, settings) }

    companion object {
        @Volatile private var instance: AppGraph? = null
        fun get(context: Context): AppGraph =
            instance ?: synchronized(this) { instance ?: AppGraph(context).also { instance = it } }
    }
}
