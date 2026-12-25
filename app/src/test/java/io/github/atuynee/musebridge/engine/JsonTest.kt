package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsonTest {
    @Test
    fun roundTripNestedValues() {
        val src = linkedMapOf(
            "s" to "hi \"there\"\n\u00e9",
            "i" to 42L,
            "d" to 0.25,
            "b" to true,
            "n" to null,
            "l" to listOf(1L, "two", listOf(3L)),
            "o" to linkedMapOf("k" to "v")
        )
        val text = Json.stringify(src)
        val back = Json.parseObject(text)
        assertEquals(src, back)
    }

    @Test
    fun parsesUnicodeEscapesAndWhitespace() {
        val o = Json.parseObject(" { \"a\" : \"\\u0041\\t\" , \"b\":[ ] } ")
        assertEquals("A\t", o.str("a"))
        assertTrue(o.list("b").isEmpty())
    }

    @Test
    fun wholeDoublesAreWrittenAsIntegers() {
        assertEquals("[1,1.5,null]", Json.stringify(listOf(1.0, 1.5, Double.NaN)))
    }

    @Test
    fun rejectsMalformedInput() {
        for (bad in listOf("{", "{\"a\":}", "[1,]", "tru", "{\"a\":1} x", "\"unterminated")) {
            try {
                Json.parse(bad)
                fail("should reject: $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun helpersHandleMissingAndWrongTypes() {
        val o = Json.parseObject("{\"n\":3,\"s\":\"x\"}")
        assertEquals(3, o.int("n", 0))
        assertEquals("", o.str("n"))
        assertNull(o.strOrNull("missing"))
        assertEquals(1.5, o.num("missing", 1.5), 0.0)
    }
}
