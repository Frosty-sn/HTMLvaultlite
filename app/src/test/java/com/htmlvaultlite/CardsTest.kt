package com.htmlvaultlite

import org.junit.Assert.*
import org.junit.Test

class CardsTest {
    @Test fun rejectsEscapes() {
        assertNull(Cards.parts("../x.html"))
        assertNull(Cards.parts("a/../../x"))
        assertNull(Cards.parts("/etc/passwd"))
        assertNull(Cards.parts("a\b"))
    }
    @Test fun skipsHidden() {
        assertEquals(emptyList<String>(), Cards.parts(".htmlvaultlite/x.json"))
        assertEquals(emptyList<String>(), Cards.parts("__MACOSX/a"))
        assertEquals(listOf("img", "a b.png"), Cards.parts("img/a b.png"))
    }
    @Test fun layout() {
        assertEquals(0, Cards.stripFor(listOf(listOf("index.html"), listOf("a.png"))))
        assertEquals(1, Cards.stripFor(listOf(listOf("card", "index.html"), listOf("card", "a.png"))))
        assertThrows(Cards.BadCard::class.java) { Cards.stripFor(listOf(listOf("a.png"))) }
        assertThrows(Cards.BadCard::class.java) { Cards.stripFor(listOf(listOf("x", "index.html"), listOf("y", "b"))) }
    }
}
