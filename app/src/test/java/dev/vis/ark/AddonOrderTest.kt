package dev.vis.ark

import dev.vis.ark.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Test

class AddonOrderTest {

    data class MockAddon(val id: String, val name: String)

    @Test
    fun sortAddonsByOrderRespectsCustomOrderAndAppendsUnlistedAtEnd() {
        // Setup a test order
        Prefs.addonOrder.clear()
        Prefs.addonOrder.addAll(listOf("addon-c", "addon-a"))

        val items = listOf(
            MockAddon("addon-a", "Addon A"),
            MockAddon("addon-b", "Addon B"),
            MockAddon("addon-c", "Addon C"),
            MockAddon("addon-d", "Addon D"),
        )

        val sorted = Prefs.sortAddonsByOrder(items) { it.id }
        val sortedIds = sorted.map { it.id }

        // addon-c is 1st (index 0 in order), addon-a is 2nd (index 1), then unlisted addon-b and addon-d
        assertEquals(listOf("addon-c", "addon-a", "addon-b", "addon-d"), sortedIds)

        // Clear when done
        Prefs.addonOrder.clear()
    }

    @Test
    fun sortAddonsByOrderReturnsOriginalWhenOrderIsEmpty() {
        Prefs.addonOrder.clear()

        val items = listOf(
            MockAddon("addon-1", "One"),
            MockAddon("addon-2", "Two"),
            MockAddon("addon-3", "Three"),
        )

        val sorted = Prefs.sortAddonsByOrder(items) { it.id }
        assertEquals(items, sorted)
    }

    @Test
    fun reorderingReversesOrderAccurately() {
        Prefs.addonOrder.clear()
        val original = listOf("ext-1", "ext-2", "ext-3")
        val reversed = original.reversed()

        Prefs.addonOrder.addAll(reversed)

        val items = original.map { MockAddon(it, "Name $it") }
        val sorted = Prefs.sortAddonsByOrder(items) { it.id }

        assertEquals(listOf("ext-3", "ext-2", "ext-1"), sorted.map { it.id })
        Prefs.addonOrder.clear()
    }
}
