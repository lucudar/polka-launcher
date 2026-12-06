package dev.lucudar.polka

import org.junit.Assert.assertEquals
import org.junit.Test

class WeatherTest {
    private fun weather(temp: Double = 0.0, code: Int = 0) =
        WeatherNow(temp, code, Place("Тестовый город", 0.0, 0.0), at = 0L)

    @Test
    fun positiveTemperatureHasPlusSign() {
        assertEquals("+3°", weather(temp = 3.2).tempText)
    }

    @Test
    fun negativeTemperatureUsesEnDash() {
        assertEquals("\u20135°", weather(temp = -5.2).tempText)
    }

    @Test
    fun zeroTemperatureHasNoSign() {
        assertEquals("0°", weather(temp = 0.0).tempText)
    }

    @Test
    fun smallNegativeTemperatureRoundsToUnsignedZero() {
        assertEquals("0°", weather(temp = -0.4).tempText)
    }

    @Test
    fun halfDegreeRoundsUp() {
        assertEquals("+1°", weather(temp = 0.5).tempText)
    }

    @Test
    fun clearSky() = assertWords("ясно", 0)

    @Test
    fun mainlyClearSky() = assertWords("малооблачно", 1)

    @Test
    fun partlyCloudySky() = assertWords("облачно", 2)

    @Test
    fun overcastSky() = assertWords("пасмурно", 3)

    @Test
    fun fog() = assertWords("туман", 45, 48)

    @Test
    fun drizzleIncludingFreezingDrizzle() = assertWords("морось", 51, 53, 55, 56, 57)

    @Test
    fun rainIncludingFreezingRain() = assertWords("дождь", 61, 63, 65, 66, 67)

    @Test
    fun snowIncludingGrainsAndShowers() = assertWords("снег", 71, 73, 75, 77, 85, 86)

    @Test
    fun rainShowers() = assertWords("ливень", 80, 81, 82)

    @Test
    fun thunderstormsIncludingHail() = assertWords("гроза", 95, 96, 99)

    @Test
    fun unknownCodeHasNoWord() = assertWords("", -1, 4, 100)

    private fun assertWords(expected: String, vararg codes: Int) {
        for (code in codes) {
            assertEquals("WMO $code", expected, weather(code = code).word)
        }
    }
}
