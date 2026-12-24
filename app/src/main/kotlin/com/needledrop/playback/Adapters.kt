package com.needledrop.playback

import android.content.Context
import com.needledrop.domain.AutoPick
import com.needledrop.library.TrackOverrideEntity
import com.needledrop.domain.Track
import com.needledrop.domain.VolumeSettings
import com.needledrop.engine.NativeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.needledrop.library.FileAccess
import com.needledrop.library.LibraryRepository

class LibraryTrackAccess(private val repo: LibraryRepository, private val files: FileAccess) : TrackAccess {
    override suspend fun analysisFor(trackId: Long) = repo.analysisFor(trackId)
    override suspend fun analyzeNow(trackId: Long) = repo.analyzeNow(trackId)
    override suspend fun musicFor(trackId: Long) = repo.musicFor(trackId)
    override suspend fun openFd(track: Track) = files.openFd(track.uri)
    override fun closeFd(fd: Int) = android.os.ParcelFileDescriptor.adoptFd(fd).close()
    override suspend fun extOf(trackId: Long) = repo.extOf(trackId)
    override suspend fun unreachableTracksWith(track: Track) = repo.unreachableTracksWith(track.id)
    override suspend fun overrideFor(trackId: Long) = repo.overrideFor(trackId)
    override suspend fun saveOverride(o: TrackOverrideEntity) = repo.saveOverride(o)
    override suspend fun clearOverride(trackId: Long) = repo.clearOverride(trackId)
    override suspend fun zoomWaveform(track: Track): FloatArray? = withContext(Dispatchers.IO) {
        val ext = repo.extOf(track.id) ?: return@withContext null
        files.openFd(track.uri)?.let { NativeEngine.zoomWaveform(it, ext, DjSession.WAVEFORM_POINTS_PER_SEC) }
    }
}

class PrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.getSharedPreferences("needledrop", Context.MODE_PRIVATE)

    override var partyBoost: Boolean
        get() = prefs.getBoolean("partyBoost", false)
        set(v) = prefs.edit().putBoolean("partyBoost", v).apply()

    override var beatmix: Boolean
        get() = prefs.getBoolean("beatmix", true)
        set(v) = prefs.edit().putBoolean("beatmix", v).apply()

    override var volume: VolumeSettings
        get() {
            val d = VolumeSettings.DEFAULT
            val steps = prefs.getInt("volSteps", d.steps).takeIf { it in VolumeSettings.ALLOWED_STEPS } ?: d.steps
            val cap = prefs.getInt("volCap", -1).takeIf { it in 0..100 }
            return VolumeSettings(steps, prefs.getInt("volLevel", d.level).coerceIn(0, steps), cap)
        }
        set(v) = prefs.edit().putInt("volSteps", v.steps).putInt("volLevel", v.level).putInt("volCap", v.capPercent ?: -1).apply()

    override var minSongSec: Int
        get() = prefs.getInt("minSongSec", AutoPick.DEFAULT_MIN_SONG_SEC).takeIf { it in AutoPick.MIN_SONG_CHOICES }
            ?: AutoPick.DEFAULT_MIN_SONG_SEC
        set(v) = prefs.edit().putInt("minSongSec", v).apply()

    /** The [com.needledrop.library.LibraryRepository.ANALYZER_VERSION] failed songs were last retried for. */
    var analyzerVersion: Int
        get() = prefs.getInt("analyzerVersion", 0)
        set(v) = prefs.edit().putInt("analyzerVersion", v).apply()

    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(v) = prefs.edit().putBoolean("onboarded", v).apply()

    var daylight: Boolean
        get() = prefs.getBoolean("daylight", false)
        set(v) = prefs.edit().putBoolean("daylight", v).apply()
}
