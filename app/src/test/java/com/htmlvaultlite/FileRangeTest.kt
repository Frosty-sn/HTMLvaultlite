package com.htmlvaultlite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileRangeTest {
    private val none = LongRange.EMPTY

    @Test fun noOrBadHeaderMeansWholeFile() {
        assertNull(parseRange(null, 100))
        assertNull(parseRange("items=0-5", 100))
        assertNull(parseRange("bytes=0-1,5-6", 100))
    }

    @Test fun normalRanges() {
        assertEquals(0L..9L, parseRange("bytes=0-9", 100))
        assertEquals(50L..99L, parseRange("bytes=50-", 100))
        assertEquals(0L..99L, parseRange("bytes=0-5000", 100))   // end past the file is clamped
        assertEquals(95L..99L, parseRange("bytes=-5", 100))
        assertEquals(0L..99L, parseRange("bytes=-500", 100))     // suffix longer than the file
    }

    @Test fun unsatisfiable() {
        assertEquals(none, parseRange("bytes=100-", 100))
        assertEquals(none, parseRange("bytes=9-3", 100))
        assertEquals(none, parseRange("bytes=-", 100))
        assertEquals(none, parseRange("bytes=-0", 100))
        assertEquals(none, parseRange("bytes=0-", 0))
    }
}
