package pl.lewicowyt.notifier.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorBatteryGuideTest {
    @Test
    fun `producent z Build_MANUFACTURER i Build_BRAND`() {
        assertEquals(PhoneVendor.SAMSUNG, VendorBatteryGuide.vendorOf("samsung", "samsung"))
        assertEquals(PhoneVendor.XIAOMI, VendorBatteryGuide.vendorOf("Xiaomi", "Redmi"))
        assertEquals(PhoneVendor.XIAOMI, VendorBatteryGuide.vendorOf("Xiaomi", "POCO"))
        assertEquals(PhoneVendor.HONOR, VendorBatteryGuide.vendorOf("HONOR", "HONOR"))
        assertEquals(PhoneVendor.HUAWEI, VendorBatteryGuide.vendorOf("HUAWEI", "HUAWEI"))
        assertEquals(PhoneVendor.ONEPLUS, VendorBatteryGuide.vendorOf("OnePlus", "OnePlus"))
        assertEquals(PhoneVendor.REALME, VendorBatteryGuide.vendorOf("realme", "realme"))
        assertEquals(PhoneVendor.OPPO, VendorBatteryGuide.vendorOf("OPPO", "OPPO"))
        assertEquals(PhoneVendor.VIVO, VendorBatteryGuide.vendorOf("vivo", "iQOO"))
        assertEquals(PhoneVendor.MOTOROLA, VendorBatteryGuide.vendorOf("motorola", "motorola"))
        assertEquals(PhoneVendor.NOKIA, VendorBatteryGuide.vendorOf("HMD Global", "Nokia"))
        assertEquals(PhoneVendor.GOOGLE, VendorBatteryGuide.vendorOf("Google", "google"))
        assertEquals(PhoneVendor.OTHER, VendorBatteryGuide.vendorOf("Fairphone", "Fairphone"))
        assertEquals(PhoneVendor.OTHER, VendorBatteryGuide.vendorOf(null, null))
    }

    @Test
    fun `przycisk autostartu tylko dla Xiaomi, kroki zawsze, wzmianka o ntfy przy zewnętrznym dystrybutorze`() {
        assertTrue(VendorBatteryGuide.hasAutostartScreen(PhoneVendor.XIAOMI))
        PhoneVendor.entries.filter { it != PhoneVendor.XIAOMI }.forEach { assertFalse(VendorBatteryGuide.hasAutostartScreen(it)) }
        PhoneVendor.entries.forEach { v ->
            val steps = VendorBatteryGuide.steps(v)
            assertTrue("$v ma kroki", steps.isNotEmpty())
            assertTrue("$v: bez ntfy domyślnie", steps.none { it.contains("ntfy") })
            assertTrue("$v: ntfy przy dystrybutorze", VendorBatteryGuide.steps(v, notificationsNeedExternalDistributor = true).any { it.contains("ntfy") })
        }
        assertTrue(VendorBatteryGuide.steps(PhoneVendor.SAMSUNG).any { it.contains("głębokim uśpieniu") })
        assertTrue(VendorBatteryGuide.steps(PhoneVendor.XIAOMI).any { it.contains("Autostart") })
    }

    @Test
    fun `adresy dontkillmyapp — sprawdzone strony, Honor na stronie Huawei, inni na głównej`() {
        assertEquals("https://dontkillmyapp.com/samsung", PhoneVendor.SAMSUNG.dontKillMyAppUrl)
        assertEquals("https://dontkillmyapp.com/huawei", PhoneVendor.HONOR.dontKillMyAppUrl)
        assertEquals("https://dontkillmyapp.com/", PhoneVendor.OTHER.dontKillMyAppUrl)
        PhoneVendor.entries.forEach { assertTrue(it.dontKillMyAppUrl.startsWith("https://dontkillmyapp.com/")) }
    }
}
