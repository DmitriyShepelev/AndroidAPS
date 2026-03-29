package app.aaps.plugins.diabetescopilot

import org.junit.Assert.assertNotNull
import org.junit.Test

class DiabetesCopilotServiceTest {

    @Test
    fun testServiceInstantiation() {
        val service = DiabetesCopilotService()
        assertNotNull(service)
    }
}
