package com.needledrop.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class YearTagsTest {
    @Test fun plainYear() = assertEquals(1976, YearTags.parse("1976"))
    @Test fun isoDate() = assertEquals(1976, YearTags.parse("1976-05-01"))
    @Test fun yearSlashMonth() = assertEquals(1976, YearTags.parse("1976/05"))
    @Test fun whitespace() = assertEquals(2020, YearTags.parse(" 2020 "))
    @Test fun nullIsNull() = assertNull(YearTags.parse(null))
    @Test fun emptyIsNull() = assertNull(YearTags.parse(""))
    @Test fun zeroIsNull() = assertNull(YearTags.parse("0"))
    @Test fun lettersAreNull() = assertNull(YearTags.parse("abc"))
    @Test fun tooOldIsNull() = assertNull(YearTags.parse("1899"))
    @Test fun tooNewIsNull() = assertNull(YearTags.parse("2101"))
    @Test fun twoDigitIsNull() = assertNull(YearTags.parse("76"))
}

class TrackDefaultsTest {
    @Test fun titleFromFileNameStripsExtensionAndTrackNumber() =
        assertEquals("Saturday in the Park", TrackDefaults.titleFromFileName("03 - Saturday in the Park.mp3"))
    @Test fun titleFromFileNameUnderscores() = assertEquals("Crash Into Me", TrackDefaults.titleFromFileName("Crash_Into_Me.flac"))
    @Test fun titleFromFileNameNoExtension() = assertEquals("Levitating", TrackDefaults.titleFromFileName("Levitating"))
}
