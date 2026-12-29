package io.github.a092devs.nexfusion.extras.life360

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Modifier
import kotlin.io.use

/**
 * Verifies the dynamic anchors in `Life360Symbols.kt` against the real APK.
 *
 * `FingerprintsKtTest` only exercises `FindFunc` properties, so the class resolvers here are
 * covered by this test instead. It asserts the *shape* of each discovered class, which is the
 * contract the patch relies on: a rename or reshape in a future build should make this fail rather
 * than silently patch the wrong thing.
 *
 * Runs only when `binaries/` holds the target APK, matching how the rest of the suite is gated.
 */
class Life360SymbolsTest {

    private val apk: File? = File("binaries").listFiles()
        ?.filter { it.name.startsWith("com.life360.android.safetymapd") }
        ?.maxByOrNull { it.name }

    private fun <T> withBridge(block: (DexKitBridge) -> T): T? {
        val file = apk ?: return null
        try {
            System.loadLibrary("dexkit")
        } catch (_: UnsatisfiedLinkError) {
            System.loadLibrary("libdexkit")
        }
        return DexKitBridge.create(file.absolutePath).use(block)
    }

    @Test
    fun `tier enum is the one holding the SKU ids`() {
        withBridge { bridge ->
            val found = life360TierEnum(bridge)
            // Every tier constant is a field of the enum's own type, and the SKU id lives in a
            // String field. The constant set is what matters, not the field count, so only the
            // ones the patch reads are asserted.
            for (name in listOf("PLATINUM", "SILVER", "GOLD", "FREE")) {
                assertNotNull(
                    found.fields.firstOrNull { it.name == name && it.typeName == found.name },
                    "tier constant " + name,
                )
            }
            // The SKU id is read from a String field, never hardcoded, so assert the shape.
            assertEquals(
                1,
                found.fields.count { it.typeName == "java.lang.String" },
                "single String field holding the SKU id",
            )
        }
    }

    @Test
    fun `currency enum carries the ISO code constants`() {
        withBridge { bridge ->
            val found = life360CurrencyEnum(bridge)
            for (name in listOf("USD", "CAD", "GBP", "AUD", "NZD")) {
                assertNotNull(found.fields.firstOrNull { it.name == name }, "currency " + name)
            }
        }
    }

    @Test
    fun `reimbursement value class is the manager's own return type`() {
        withBridge { bridge ->
            val found = life360Reimbursement(bridge)
            val fields = found.fields.filterNot { Modifier.isStatic(it.modifiers) }
            assertEquals(2, fields.size, "reimbursement fields")
            assertTrue(fields.any { it.typeName == "int" }, "cents field")
        }
    }

    @Test
    fun `emergency dispatch and limited quota are found by their render text`() {
        withBridge { bridge ->
            val dispatch = life360EmergencyDispatch(bridge)
            assertTrue(dispatch.fields.any { it.typeName == "boolean" })

            val quota = life360LimitedQuota(bridge)
            assertTrue(quota.fields.any { it.typeName == "int" })
        }
    }

    @Test
    fun `membership state and tab are linked through setMembershipState`() {
        withBridge { bridge ->
            val state = life360MembershipState(bridge)
            val instanceFields = state.fields.filterNot { Modifier.isStatic(it.modifiers) }
            assertEquals(2, instanceFields.size, "membership state fields")
            assertTrue(instanceFields.any { it.typeName == "boolean" }, "purchased flag")
            assertTrue(
                instanceFields.any { it.typeName == life360TierEnum(bridge).name },
                "selected tier",
            )

            // The view's setter takes the base state type, so the contract is that the unique
            // declaring class is the same screen the state belongs to.
            val tab = life360MembershipTab(bridge)
            assertTrue(
                tab.methods.any { it.methodName == "setMembershipState" && it.paramCount == 1 },
                "tab.setMembershipState(state)",
            )
        }
    }

    @Test
    fun `parcelable billing models are shaped as expected`() {
        withBridge { bridge ->
            val prices = life360Prices(bridge)
            val priceTypes = prices.fields.map { it.typeName }
            assertEquals(2, priceTypes.count { it == "double" }, "Prices doubles")
            assertEquals(3, priceTypes.count { it == "java.lang.String" }, "Prices strings")

            val products = life360AvailableProductIds(bridge)
            assertEquals(4, products.fields.count { it.typeName == "java.util.List" })

            val skuInfo = life360PurchasedSkuInfo(bridge)
            assertEquals(12, skuInfo.fields.size, "PurchasedSkuInfo fields")
        }
    }

    @Test
    fun `roadside and tile values resolve through the manager`() {
        withBridge { bridge ->
            assertNotNull(life360RoadsideAvailable(bridge))

            val tile = life360TilePackage(bridge)
            val instanceMethods = tile.methods.filterNot { Modifier.isStatic(it.modifiers) }
            assertEquals(
                5,
                instanceMethods.count { it.paramCount == 0 && it.returnTypeName == "int" },
                "tile int accessors",
            )
        }
    }

    @Test
    fun `flag evaluator is the 4-arg boolean read`() {
        withBridge { bridge ->
            val found = findFlagEvaluator(bridge)
            assertEquals(4, found.paramCount)
            assertEquals("java.lang.Object", found.returnTypeName)
        }
    }

    @Test
    fun `premium flag field is the static Boolean the retention reader calls`() {
        withBridge { bridge ->
            val field = bridge.life360PremiumFlagField()
            assertNotNull(field, "premium flag field")
            assertEquals("java.lang.Boolean", field!!.typeName)
            assertTrue(Modifier.isStatic(field.modifiers))
        }
    }
}
