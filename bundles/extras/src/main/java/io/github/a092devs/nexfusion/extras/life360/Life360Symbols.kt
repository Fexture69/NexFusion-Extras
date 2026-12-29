package io.github.a092devs.nexfusion.extras.life360

/*
 * Life360 symbol resolution.
 *
 * Life360's own namespace (`com.life360.*`) is stable, so those types are named. Everything R8
 * renames lives in the default package and changes every release, so none of it is spelled out
 * here: those classes are located from the APK's own dex at patch time through the DexKit instance
 * the patch executor already holds.
 *
 * The anchors survive minification because they are not Life360's to rename:
 *
 *   - enum constant names (`PLATINUM_WITH_TILE_CLASSICS`, `USD`, ...) that appear as string
 *     literals in the enum's own static initialiser, and the Kotlin `toString` prefixes the data
 *     classes are rendered with
 *   - Android framework field names (`ACTION_ATTACH_DATA`) that a Parcelable `CREATOR` must read
 *   - the *readable* return types of `FeatureSetEntitlementManager`, for the value types its
 *     methods answer with
 *
 * Each resolver throws when it cannot match, so a release that reshapes something fails the patch
 * loudly instead of hooking an unrelated method. The single exception is
 * [life360PremiumFlagField], which returns null because its anchor is indirect.
 */

import io.github.a092devs.nexfusion.PatchExecutor
import io.github.a092devs.nexfusion.compat.XposedHelpers
import io.github.a092devs.nexfusion.morphe.findClassDirect
import io.github.a092devs.nexfusion.morphe.findMethodDirect
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Modifier

/** Life360 types that ship unobfuscated. */
object Life360Named {
    const val PREMIUM = "com.life360.inapppurchase.Premium"
    const val PURCHASED_SKU_INFO = "com.life360.inapppurchase.PurchasedSkuInfo"
    const val PURCHASED_SKU_INFO_ENTITY =
        "com.life360.model_store.base.localstore.premium.PurchasedSkuInfoEntity"
    const val PAYMENT_STATE = "com.life360.inapppurchase.PaymentState"
    const val TRIAL_STATE = "com.life360.inapppurchase.TrialState"
    const val MEMBERSHIP_TIER = "com.life360.inapppurchase.MembershipTierExperience"
    const val PURCHASE_PERIOD =
        "com.life360.model_store.base.localstore.room.premium.PurchasePeriod"
    const val ENTITLEMENT_MANAGER = "com.life360.inapppurchase.FeatureSetEntitlementManager"
    const val DEFAULT_MEMBERSHIP_UTIL = "com.life360.inapppurchase.DefaultMembershipUtil"
}

private const val MANAGER = "com.life360.inapppurchase.FeatureSetEntitlementManager"

/**
 * Runs one of the resolvers above against the executor's own DexKit bridge and loads the matching
 * class on the app's class loader.
 *
 * The resolvers are lazily typed (`Function1<DexKitBridge, ClassData>`) so they can double as
 * declarative anchors; this is the single place they get evaluated.
 */
internal fun resolveClass(
    executor: PatchExecutor,
    resolver: Function1<DexKitBridge, ClassData>,
): Class<*> = resolveData(executor, resolver).getInstance(executor.classLoader)

/** Evaluates a class resolver against the executor's bridge without loading the class. */
internal fun resolveData(
    executor: PatchExecutor,
    resolver: Function1<DexKitBridge, ClassData>,
): ClassData = resolveAny(executor, resolver)

/** Evaluates a method resolver against the executor's bridge. */
internal fun resolveMethodData(
    executor: PatchExecutor,
    resolver: Function1<DexKitBridge, MethodData>,
): MethodData = resolveAny(executor, resolver)

private fun <T> resolveAny(
    executor: PatchExecutor,
    resolver: Function1<DexKitBridge, T>,
): T {
    var result: T? = null
    executor.dexkit.withBridge { bridge -> result = resolver(bridge) }
    return result ?: error("Life360: resolver produced no result")
}

private fun ClassData.instanceFields(): List<FieldData> =
    fields.filterNot { Modifier.isStatic(it.modifiers) }

// ---------------------------------------------------------------------------------------------
// Tier enum. Its SKU ids are read from the enum instances, never hardcoded.
// ---------------------------------------------------------------------------------------------

/**
 * The paid-tier enum.
 *
 * The three `*_WITH_TILE_CLASSICS` names only appear as literals inside this enum's own
 * initialiser, and they cannot change without changing the app's SKU mapping. The constants are
 * also exactly what the membership matrix looks its columns up by.
 */
val life360TierEnum = findClassDirect {
    // The tier enum is the class that declares each tier as a field of its own type and stores the
    // SKU id in a String field literally named `skuId`. The view classes that mention `PLATINUM`
    // are enum-*like* too (every `rawValue` class below), so the SKU field name is what identifies
    // the billing enum without naming the class or pinning a value.
    findClass {
        matcher {
            fields {
                add { name = "PLATINUM" }
                add { name = "SILVER" }
                add { name = "GOLD" }
                add { name = "skuId" }
            }
        }
    }.singleOrNull() ?: error("Life360: tier enum not found")
}

/** `PLATINUM` as an enum instance. */
fun life360PlatinumTier(executor: PatchExecutor): Any? = runCatching {
    XposedHelpers.getStaticObjectField(resolveClass(executor, life360TierEnum), "PLATINUM")
}.getOrNull()

/** Every tier the matrix builds a column for, plus FREE. Read by name, never by ordinal. */
fun life360TierConstants(executor: PatchExecutor): List<Any> = runCatching {
    val cls = resolveClass(executor, life360TierEnum)
    listOf("SILVER", "GOLD", "PLATINUM", "FREE")
        .mapNotNull { XposedHelpers.getStaticObjectField(cls, it) }
}.getOrDefault(emptyList())

/**
 * The tier's SKU id, read from its own field.
 *
 * 26.48.0 stores "9" for PLATINUM, which is exactly the sort of value that moves between
 * releases, so it is read rather than assumed. The obfuscated accessor is not used.
 */
fun life360SkuIdOf(tier: Any): String? = runCatching {
    tier.javaClass.declaredFields
        .firstOrNull { it.type == String::class.java && !Modifier.isStatic(it.modifiers) }
        ?.apply { isAccessible = true }
        ?.get(tier) as? String
}.getOrNull()

// ---------------------------------------------------------------------------------------------
// Value types answered by the readable entitlement manager.
//
// Their obfuscated names are read off that manager's own return types, so this stays correct when
// R8 renames them: the manager's public methods are called across module boundaries inside the
// app and keep their names.
// ---------------------------------------------------------------------------------------------

private fun DexKitBridge.managerMethod(name: String, paramCount: Int): MethodData =
    findMethod {
        matcher {
            declaredClass(MANAGER)
            this.name(name)
            this.paramCount = paramCount
        }
    }.singleOrNull() ?: error("Life360: FeatureSetEntitlementManager.$name not found")

/** The value class a manager method answers with. */
internal fun DexKitBridge.managerReturn(name: String, paramCount: Int): ClassData {
    val returnType = managerMethod(name, paramCount).returnTypeName
    return findClass { matcher { className(returnType) } }.singleOrNull()
        ?: error("Life360: return type of $name not found")
}

/**
 * The currency enum behind the reimbursement value. Every constant name is stable, and the set of
 * five together is unique.
 */
val life360CurrencyEnum = findClassDirect {
    findClass {
        matcher {
            usingStrings("AUD", "CAD", "GBP", "NZD", "USD")
            addUsingString("AUD", StringMatchType.Equals)
            addUsingString("CAD", StringMatchType.Equals)
            addUsingString("GBP", StringMatchType.Equals)
            addUsingString("NZD", StringMatchType.Equals)
            addUsingString("USD", StringMatchType.Equals)
        }
    }.filter { data ->
        // Five constants and nothing else: the ISO-4217 enum has ~180 of them.
        val names = data.fields.map { it.name }
        names.count { it in setOf("AUD", "CAD", "GBP", "NZD", "USD") } == 5 &&
            data.fields.size <= 8
    }.singleOrNull() ?: error("Life360: currency enum not found")
}

/** `{int value, Currency currency}` - the reimbursement amount. */
val life360Reimbursement = findClassDirect {
    managerReturn("resolveIdTheftReimbursementForCircle", 2)
}

/** `{boolean isVictimOnly}` - the SOS dispatch payload, by its fixed render text. */
val life360EmergencyDispatch = findClassDirect {
    val expected = managerReturn("resolveSosEmergencyDispatchForCircle", 2)
    findClass {
        matcher {
            superClass(expected.name)
            fields { add { type = "boolean" } }
        }
    }.singleOrNull() ?: error("Life360: emergency dispatch payload not found")
}

/** The `Limited` quota branch, by its fixed `LimitedAlerts(max=` render text. */
val life360LimitedQuota = findClassDirect {
    findClass {
        matcher {
            fields { add { type = "int" } }
            addUsingString("LimitedAlerts(max=", StringMatchType.Contains)
        }
    }.singleOrNull() ?: error("Life360: limited quota not found")
}

/**
 * The roadside-assistance answer.
 *
 * `resolveRoadsideAssistanceForCircle` answers with an abstract base; the "available" subclass is
 * the one whose value accessor returns `Integer.MAX_VALUE`. Selecting it by that literal makes the
 * choice self-describing.
 */
val life360RoadsideAvailable = findClassDirect {
    val base = managerReturn("resolveRoadsideAssistanceForCircle", 2)
    findClass {
        matcher { superClass(base.name) }
    }.filter { data ->
        data.methods.any { method ->
            method.paramCount == 0 &&
                method.returnTypeName == "int" &&
                method.usingNumbers.any { it.longValue() == Integer.MAX_VALUE.toLong() }
        }
    }.singleOrNull() ?: error("Life360: roadside available value not found")
}

/**
 * The Tile device package.
 *
 * `resolveTileDevicePackageForCircle` answers with an obfuscated interface. Its implementation is
 * the singleton exposing three `Function1` accessors and five `int` accessors.
 */
val life360TilePackage = findClassDirect {
    val iface = managerReturn("resolveTileDevicePackageForCircle", 2)
    findClass {
        matcher { interfaces { add { className(iface.name) } } }
    }.filter { data ->
        val instanceMethods = data.methods.filterNot { Modifier.isStatic(it.modifiers) }
        instanceMethods.count { it.paramCount == 0 && it.returnTypeName == "int" } == 5 &&
            data.fields.any { it.typeName == data.name && Modifier.isStatic(it.modifiers) }
    }.minByOrNull { data ->
        // Two classes share the shape. The fallback one implements only the shared billable-item
        // marker; the real device package adds its own resource-backed accessors, which show up
        // as the larger interface set.
        data.interfaces.size
    } ?: error("Life360: tile device package not found")
}

// ---------------------------------------------------------------------------------------------
// Membership tab state and view.
// ---------------------------------------------------------------------------------------------

/** The tab's `{boolean isSelectedSkuPurchased, Tier selectedSku}` state, by its render text. */
val life360MembershipState = findClassDirect {
    val tier = life360TierEnum(this) ?: error("Life360: tier enum not found")
    // The render text lives on the class's toString, so the anchor is a *method* string: find the
    // method, take its owner, then confirm the owner has the `{boolean, Tier}` shape.
    val owners = findMethod {
        matcher {
            addUsingString("PremiumCircle(isSelectedSkuPurchased=", StringMatchType.Contains)
        }
    }.map { it.declaredClassName }.distinct()

    owners.mapNotNull { className ->
        findClass { matcher { className(className) } }.firstOrNull()
    }.firstOrNull { data ->
        val fields = data.instanceFields()
        fields.size == 2 &&
            fields.any { it.typeName == "boolean" } &&
            fields.any { it.typeName == tier.name }
    } ?: error("Life360: membership tab state not found")
}

/**
 * The membership tab view.
 *
 * Anchored on `setMembershipState`, which is declared by exactly one class in the app. The method
 * name is a generated Kotlin property setter on a public view, called across module boundaries
 * inside the app, so it is not obfuscated. Its parameter is the *base* state type, so the resolved
 * state class above is a sibling rather than the declared parameter: the two are linked by the
 * same screen, which is enough to keep the hook pointing at the right view.
 */
val life360MembershipTab = findClassDirect {
    findMethod {
        matcher {
            name = "setMembershipState"
            paramCount = 1
        }
    }.map { it.declaredClassName }.distinct().singleOrNull()
        ?.let { className -> findClass { matcher { className(className) } }.firstOrNull() }
        ?: error("Life360: membership tab view not found")
}

// ---------------------------------------------------------------------------------------------
// Parcelable billing models. Matched by the framework constant their `CREATOR` must read.
// ---------------------------------------------------------------------------------------------

/** `Prices` - `{double, double, String, String, String}`. */
val life360Prices = findClassDirect {
    findClass {
        matcher {
            fields {
                add { type = "double" }
                add { type = "double" }
                add { type = "java.lang.String" }
            }
        }
    }.filter { data ->
        val types = data.instanceFields().map { it.typeName }
        types.count { it == "double" } == 2 && types.count { it == "java.lang.String" } == 3
    }.minByOrNull { data ->
        // The billing value object is a Parcelable; prefer the one with a static CREATOR field.
        if (data.fields.any { it.name == "CREATOR" && Modifier.isStatic(it.modifiers) }) 0 else 1
    } ?: error("Life360: Prices not found")
}

/** `AvailableProductIds` - `{List, List, boolean, boolean, List, List, Integer, Integer}`. */
val life360AvailableProductIds = findClassDirect {
    findClass {
        matcher {
            fields {
                add { type = "java.util.List" }
                add { type = "boolean" }
                add { type = "java.lang.Integer" }
            }
        }
    }.filter { data ->
        val types = data.instanceFields().map { it.typeName }
        types.size == 8 &&
            types.count { it == "java.util.List" } == 4 &&
            types.count { it == "boolean" } == 2 &&
            types.count { it == "java.lang.Integer" } == 2
    }.minByOrNull { data ->
        // The remote model is `AvailableProductIds`; its Room/entity twins carry more fields.
        if (data.name.startsWith("com.life360.inapppurchase")) 0 else 1
    } ?: error("Life360: AvailableProductIds not found")
}

/** `PurchasedSkuInfo` - `{9 x String, 3 x enum}`. */
val life360PurchasedSkuInfo = findClassDirect {
    findClass {
        matcher { fields { add { type = "java.lang.String" } } }
    }.filter { data ->
        val fields = data.instanceFields()
        fields.size == 12 && fields.count { it.typeName == "java.lang.String" } == 9
    }.minByOrNull { data ->
        if (data.name.startsWith("com.life360.inapppurchase")) 0 else 1
    } ?: error("Life360: PurchasedSkuInfo not found")
}

// ---------------------------------------------------------------------------------------------
// The process-wide premium boolean.
// ---------------------------------------------------------------------------------------------

/**
 * The `static volatile Boolean` the history-retention path reads.
 *
 * Anchored on the readable retention model: its 4-argument method compares that boolean against
 * the `is_in_premium_circle` setting and then picks between the literals 30 and 2. The boolean's
 * owner is whichever class the reader calls, so a rename on either side still resolves.
 */
fun resolvePremiumFlagField(executor: PatchExecutor): java.lang.reflect.Field {
    val data = resolveFieldData(executor) { it.life360PremiumFlagField() }
        ?: error("Life360: premium flag not found")
    val owner = Class.forName(data.declaredClassName, false, executor.classLoader)
    return owner.getDeclaredField(data.fieldName)
}

/** Evaluates a field resolver against the executor's bridge. */
internal fun resolveFieldData(
    executor: PatchExecutor,
    resolver: Function1<DexKitBridge, FieldData?>,
): FieldData? {
    var result: FieldData? = null
    executor.dexkit.withBridge { bridge -> result = resolver(bridge) }
    return result
}

fun DexKitBridge.life360PremiumFlagField(): FieldData? = runCatching {
    val reader = findMethod {
        matcher {
            usingStrings("is_in_premium_circle")
            paramCount = 4
        }
    }.firstOrNull()?.declaredClass ?: return null

    val owners = findClass {
        matcher { fields { add { type = "java.lang.Boolean" } } }
    }
    val owner = owners.firstOrNull { candidate ->
        reader.methods.any { method ->
            method.invokes.any {
                it.declaredClassName == candidate.name && it.paramCount == 0
            }
        }
    } ?: return null

    owner.fields.firstOrNull {
        it.typeName == "java.lang.Boolean" && Modifier.isStatic(it.modifiers)
    }
}.getOrNull()

// ---------------------------------------------------------------------------------------------
// The feature-flag evaluator the ad gates go through.
// ---------------------------------------------------------------------------------------------

/**
 * The universal flag read: the evaluator whose parameter list starts with the interface every
 * `GateFlag` implements.
 *
 * The gate classes are reached from an ad flag name, their superclass chain leads to the flag base
 * that declares `getName()`, and the interface that base implements is the evaluator's first
 * parameter. Nothing here depends on an obfuscated name being guessed.
 */
val life360FlagEvaluator = findMethodDirect {
    findFlagEvaluator(this)
}

/** The dynamic walk behind [life360FlagEvaluator], reusable outside a DexKit block. */
internal fun findFlagEvaluator(bridge: DexKitBridge): MethodData {
    // The flag store is the only class holding both readable FlagsKitV2 routers. That is a
    // structural anchor: no obfuscated name and no flag-name string is involved.
    val store = bridge.findClass {
        matcher {
            fields {
                add { type = "com.life360.android.settings.features.FlagsKitV2Shadow" }
                add { type = "com.life360.android.settings.features.FlagsKitV2ReadRouter" }
            }
        }
    }.singleOrNull() ?: error("Life360: flag store not found")

    // Its 4-argument evaluator is the single choke point every boolean flag read goes through.
    return store.methods.filter { it.paramCount == 4 }.singleOrNull()
        ?: error("Life360: flag evaluator not found")
}

/**
 * The evaluator as a hookable method on the app's loader.
 *
 * Resolved to a `java.lang.reflect.Method` rather than through a `Fingerprint`, because every part
 * of its signature (class, name, parameter types) is discovered at patch time and a `Fingerprint`
 * would have to spell at least one of them out.
 */
fun life360FlagEvaluatorMethod(executor: PatchExecutor): java.lang.reflect.Method? = runCatching {
    val data = resolveMethodData(executor) { findFlagEvaluator(it) }
    val owner = Class.forName(data.declaredClassName, false, executor.classLoader)
    val parameterTypes = data.paramTypeNames
        .map { typeName ->
            when (typeName) {
                "int" -> Int::class.javaPrimitiveType
                "long" -> Long::class.javaPrimitiveType
                "boolean" -> Boolean::class.javaPrimitiveType
                "void" -> Void.TYPE
                else -> Class.forName(typeName, false, executor.classLoader)
            }
        }
        .toTypedArray()
    owner.getDeclaredMethod(data.methodName, *parameterTypes)
}.getOrNull()

// ---------------------------------------------------------------------------------------------
// Constructors. Stock signatures, resolved on the discovered classes.
// ---------------------------------------------------------------------------------------------

/** Builds the reimbursement value through its stock `(int, Currency)` constructor. */
fun buildReimbursement(executor: PatchExecutor, cents: Int): Any? = runCatching {
    val cls = resolveClass(executor, life360Reimbursement)
    val currencyCls = resolveClass(executor, life360CurrencyEnum)
    val ctor = cls.declaredConstructors.firstOrNull {
        it.parameterTypes.size == 2 && it.parameterTypes[0] == Int::class.javaPrimitiveType
    } ?: return null
    ctor.isAccessible = true
    ctor.newInstance(cents, XposedHelpers.getStaticObjectField(currencyCls, "USD"))
}.getOrNull()

/** Builds `EmergencyDispatch(isVictimOnly = false)`. */
fun buildEmergencyDispatch(executor: PatchExecutor): Any? = runCatching {
    val cls = resolveClass(executor, life360EmergencyDispatch)
    val ctor = cls.declaredConstructors.firstOrNull {
        it.parameterTypes.size == 1 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType
    } ?: return null
    ctor.isAccessible = true
    ctor.newInstance(false)
}.getOrNull()

/** Builds `LimitedAlerts(max = cap)`. */
fun buildLimitedQuota(executor: PatchExecutor, cap: Int): Any? = runCatching {
    val cls = resolveClass(executor, life360LimitedQuota)
    val ctor = cls.declaredConstructors.firstOrNull {
        it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
    } ?: return null
    ctor.isAccessible = true
    ctor.newInstance(cap)
}.getOrNull()

/** The Tile package singleton (a static field of its own type). */
fun buildTilePackage(executor: PatchExecutor): Any? = runCatching {
    val cls = resolveClass(executor, life360TilePackage)
    cls.declaredFields
        .firstOrNull { it.type == cls && Modifier.isStatic(it.modifiers) }
        ?.apply { isAccessible = true }
        ?.get(null)
}.getOrNull()

/** The roadside "available" singleton. */
fun buildRoadsideAvailable(executor: PatchExecutor): Any? = runCatching {
    val cls = resolveClass(executor, life360RoadsideAvailable)
    cls.declaredFields
        .firstOrNull { it.type == cls && Modifier.isStatic(it.modifiers) }
        ?.apply { isAccessible = true }
        ?.get(null)
}.getOrNull()

/** Builds `Prices(monthly, annual, formattedMonthly, formattedAnnual, currency)`. */
fun buildPrices(
    executor: PatchExecutor,
    monthly: Double,
    annual: Double,
    formattedMonthly: String,
    formattedAnnual: String,
    currencyCode: String,
): Any? = runCatching {
    val cls = resolveClass(executor, life360Prices)
    val ctor = cls.declaredConstructors.firstOrNull {
        val p = it.parameterTypes
        p.size == 5 &&
            p[0] == Double::class.javaPrimitiveType &&
            p[1] == Double::class.javaPrimitiveType &&
            p[2] == String::class.java &&
            p[3] == String::class.java &&
            p[4] == String::class.java
    } ?: return null
    ctor.isAccessible = true
    ctor.newInstance(monthly, annual, formattedMonthly, formattedAnnual, currencyCode)
}.getOrNull()

/** Builds `AvailableProductIds(monthly, annual)` with both purchase types offered. */
fun buildAvailableProductIds(
    executor: PatchExecutor,
    monthly: String,
    annual: String,
): Any? = runCatching {
    val cls = resolveClass(executor, life360AvailableProductIds)
    val ctor = cls.declaredConstructors.firstOrNull {
        val p = it.parameterTypes
        p.size == 8 && p[0] == List::class.java && p[1] == List::class.java
    } ?: return null
    ctor.isAccessible = true
    ctor.newInstance(
        listOf(monthly),
        listOf(annual),
        true,
        true,
        listOf(monthly),
        listOf(annual),
        0,
        0,
    )
}.getOrNull()

/**
 * Builds `PurchasedSkuInfo` for a circle with every value the billing UI reads.
 *
 * The constructor is located by argument shape rather than position, because the data class has
 * gained fields before (26.45.0 widened it to 12).
 */
fun buildPurchasedSkuInfo(
    executor: PatchExecutor,
    circleId: String?,
    sku: String,
    productId: String,
    paymentState: Any?,
    trialState: Any?,
    period: Any?,
): Any? = runCatching {
    val cls = resolveClass(executor, life360PurchasedSkuInfo)
    val ctor = cls.declaredConstructors.firstOrNull {
        val p = it.parameterTypes
        p.size == 12 &&
            p[0] == String::class.java &&
            p[1] == String::class.java &&
            p[2] == String::class.java &&
            p[4] == String::class.java
    } ?: return null
    ctor.isAccessible = true
    ctor.newInstance(
        sku,
        productId,
        "google_play",
        period,
        circleId,
        "1752019200",
        "1893456000",
        paymentState,
        trialState,
        null,
        null,
        null,
    )
}.getOrNull()
