package com.needledrop.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.needledrop.domain.SpeakerEqLibrary
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpeakerEqStoreTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun roundTrips() {
        val lib = SpeakerEqLibrary.EMPTY.create("flat", "a").setGain("a", 0, 4.5f).setMono("a", true)
            .create("a", "b").rename("b", "Beach")!!.select("bt:JBL Flip", "a").select("usb:Dac", "b")
        SpeakerEqStore(ctx).save(lib)
        assertEquals(lib, SpeakerEqStore(ctx).load())
    }

    @Test
    fun emptyPrefsGiveEmptyLibrary() = assertEquals(SpeakerEqLibrary.EMPTY, SpeakerEqStore(ctx).load())

    @Test
    fun corruptJsonGivesEmptyLibrary() {
        ctx.getSharedPreferences("speaker_eq", Context.MODE_PRIVATE).edit().putString("library", "{not json").commit()
        assertEquals(SpeakerEqLibrary.EMPTY, SpeakerEqStore(ctx).load())
        ctx.getSharedPreferences("speaker_eq", Context.MODE_PRIVATE).edit()
            .putString("library", """{"presets":[{"id":"a","name":"A","gains":[1,2],"mono":false}],"bySpeaker":{}}""").commit()
        assertEquals(SpeakerEqLibrary.EMPTY, SpeakerEqStore(ctx).load())  // wrong band count
    }
}
