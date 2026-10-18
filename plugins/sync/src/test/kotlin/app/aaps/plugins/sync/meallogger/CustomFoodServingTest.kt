package app.aaps.plugins.sync.meallogger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.jupiter.api.Test

class CustomFoodServingTest {

    @Test
    fun editingMeasuredServingKeepsQuantityAndUnitSeparate() {
        assertEquals("40.0" to "g", parseCustomServingLabel("40.0 g"))
        assertEquals("2" to "oz", parseCustomServingLabel("2 oz"))
        assertEquals("1" to "serving", parseCustomServingLabel("1 serving"))
        assertNull(parseCustomServingLabel("serving"))
    }
}
