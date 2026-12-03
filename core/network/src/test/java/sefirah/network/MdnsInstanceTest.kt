package sefirah.network

import org.junit.Assert.assertEquals
import org.junit.Test

class MdnsInstanceTest {
    @Test
    fun stripsConflictSuffix() {
        assertEquals("ab2ac3bd9e108d66", MdnsInstance.toDeviceId("ab2ac3bd9e108d66 (2)"))
        assertEquals("c5bfc0c8-d340-4bb6-b96d-78726aef7306", MdnsInstance.toDeviceId("c5bfc0c8-d340-4bb6-b96d-78726aef7306"))
        assertEquals("Phone (Work)", MdnsInstance.toDeviceId("Phone (Work)"))
    }

    @Test
    fun prefersAdvertisedDeviceId() {
        assertEquals("real", MdnsInstance.toDeviceId("x (3)", mapOf("deviceId" to "real".toByteArray())))
        assertEquals("y", MdnsInstance.toDeviceId("y (3)", mapOf("deviceId" to " ".toByteArray())))
        assertEquals("z", MdnsInstance.toDeviceId("z (4)", mapOf("deviceId" to null)))
    }
}
