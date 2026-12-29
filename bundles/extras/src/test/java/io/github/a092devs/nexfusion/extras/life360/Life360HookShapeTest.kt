package io.github.a092devs.nexfusion.extras.life360

import org.junit.jupiter.api.Test
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import kotlin.io.use

/**
 * Confirms the resolved members have exactly the descriptors the patch hands to the runtime hook.
 *
 * The runtime resolves them on the app's own class loader; offline there is no such loader, so this
 * checks the dex side of the same contract: the declaring class, method name and parameter list the
 * patch will use must be present and unique.
 */
class Life360HookShapeTest {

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
    fun `members have the descriptors the hook installs`() {
        withBridge { b ->
            // 1. The membership tab declares all three hook points with the expected arity.
            val tab = life360MembershipTab(b)
            for ((name, arity) in listOf(
                "setMembershipState" to 1,
                "setFooterPrice" to 1,
                "onAttachedToWindow" to 0,
            )) {
                val found = tab.methods.filter {
                    it.methodName == name && it.paramCount == arity
                }
                println("SHAPE " + tab.name + "." + name + "/" + arity + " -> " + found.size)
                check(found.size == 1) { "expected exactly one " + name }
            }

            // 2. The membership state has the (tier, boolean) constructor the rewrite calls.
            val state = life360MembershipState(b)
            val tierName = life360TierEnum(b).name
            val ctor = state.methods.any {
                it.isConstructor &&
                    it.paramTypeNames == listOf(tierName, "boolean")
            }
            println("SHAPE " + state.name + "(tier,boolean) -> " + ctor)
            check(ctor) { "missing membership state constructor" }

            // 3. The flag evaluator's declaring class and descriptor describe one method.
            val evaluator = findFlagEvaluator(b)
            val owner = b.findClass { matcher { className(evaluator.declaredClassName) } }
                .singleOrNull()
            check(owner != null) { "flag evaluator owner missing" }
            val same = owner.methods.filter {
                it.methodName == evaluator.methodName &&
                    it.paramTypeNames == evaluator.paramTypeNames
            }
            println(
                "SHAPE evaluator " + evaluator.declaredClassName + "." +
                    evaluator.methodName + " -> " + same.size,
            )
            check(same.size == 1) { "flag evaluator descriptor not unique" }

            // 4. The premium flag is a static Boolean field on the class that owns it.
            val flag = b.life360PremiumFlagField()
            println("SHAPE premiumFlag -> " + flag?.declaredClassName + "." + flag?.fieldName)
            check(flag != null && flag.typeName == "java.lang.Boolean") {
                "premium flag not a Boolean"
            }
        }
    }
}
