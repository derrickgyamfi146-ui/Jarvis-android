package com.example.phoneagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SafetyTest {
    @Test fun flagsPayments() {
        assertNotNull(Safety.scan("Place order"))
        assertNotNull(Safety.scan("Pay"))
        assertNotNull(Safety.scan("Comprar ahora"))
    }
    @Test fun flagsSendingAndDeleting() {
        assertNotNull(Safety.scan("Send"))
        assertNotNull(Safety.scan("Delete conversation"))
        assertNotNull(Safety.scan("Clear chat"))
        assertNotNull(Safety.scan("Eliminar cuenta"))
        assertNotNull(Safety.scan("Factory reset"))
    }
    @Test fun readsViewIds() {
        assertEquals("btn send Message", Util.idWords("btn_sendMessage"))
        assertNotNull(Safety.scan(Util.idWords("btn_sendMessage")))
    }
    @Test fun ignoresHarmlessLabels() {
        assertNull(Safety.scan("Cancel"))
        assertNull(Safety.scan("Wi-Fi"))
        assertNull(Safety.scan("Messages"))
        assertNull(Safety.scan(""))
    }
}
