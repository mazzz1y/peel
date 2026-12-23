package wtf.mazy.peel.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

class HtmlDateTimeTest {

    @Test
    fun parsesWeeksIncludingYearRollover() {
        assertEquals(LocalDate.of(2024, 12, 30), HtmlDateTime.week("2025-W01"))
        assertEquals(LocalDate.of(2020, 12, 28), HtmlDateTime.week("2020-W53"))
        assertNull(HtmlDateTime.week("2025-W53"))
        assertEquals("2025-W01", HtmlDateTime.formatWeek(LocalDate.of(2024, 12, 30)))
    }

    @Test
    fun rejectsYearsThePickerCannotHold() {
        assertNull(HtmlDateTime.week("99999999999-W01"))
        assertNull(HtmlDateTime.week("275761-W01"))
        assertNull(HtmlDateTime.date("+999999999-01-01"))
        assertNull(HtmlDateTime.month("+999999999-01"))
        assertNull(HtmlDateTime.dateTime("+999999999-01-01T00:00"))
    }

    @Test
    fun formatsWithAsciiDigitsInAnyLocale() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
        try {
            assertEquals("2025-03", HtmlDateTime.formatMonth(LocalDate.of(2025, 3, 4)))
            assertEquals("09:05", HtmlDateTime.formatTime(LocalTime.of(9, 5)))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
