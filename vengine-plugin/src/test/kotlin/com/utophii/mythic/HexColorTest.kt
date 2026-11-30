package com.utophii.mythic

import org.bukkit.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HexColorTest {
    @Test
    fun `accepts six hex digits with or without a hash`() {
        assertEquals(Color.fromRGB(0x00ABCD), parseHexColor("#00aBcD"))
        assertEquals(Color.fromRGB(0x00ABCD), parseHexColor("00ABCD"))
        assertEquals(Color.fromRGB(0x000000), parseHexColor("#000000"))
        assertEquals(Color.fromRGB(0xFFFFFF), parseHexColor("#FFFFFF"))
        assertEquals(Color.fromRGB(0x0000FF), parseHexColor("0000fF"))
    }

    @Test
    fun `trims surrounding blanks`() {
        assertEquals(Color.fromRGB(0x9CEBFF), parseHexColor("  #9CEBFF \t"))
    }

    @Test
    fun `rejects empty, short, long, non hex and unresolved values`() {
        listOf("", "   ", "#", "#ABC", "#11223344", "#12GG56", "##123456", "# 123456",
            "<caster.var.user_color_uid2>", "0x123456", "null").forEach { raw ->
            assertNull(parseHexColor(raw), raw)
        }
    }
}
