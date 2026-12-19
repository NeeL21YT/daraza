package com.daraza.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingTest {
    @Test fun morning() { assertEquals(Greeting.MORNING, Greeting.forHour(5)); assertEquals(Greeting.MORNING, Greeting.forHour(11)) }
    @Test fun afternoon() { assertEquals(Greeting.AFTERNOON, Greeting.forHour(12)); assertEquals(Greeting.AFTERNOON, Greeting.forHour(16)) }
    @Test fun evening() { assertEquals(Greeting.EVENING, Greeting.forHour(17)); assertEquals(Greeting.EVENING, Greeting.forHour(21)) }
    @Test fun lateNight() { assertEquals(Greeting.LATE_NIGHT, Greeting.forHour(22)); assertEquals(Greeting.LATE_NIGHT, Greeting.forHour(0)); assertEquals(Greeting.LATE_NIGHT, Greeting.forHour(4)) }
}
