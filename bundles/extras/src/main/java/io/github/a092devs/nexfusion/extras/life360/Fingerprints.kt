package io.github.a092devs.nexfusion.extras.life360

import io.github.a092devs.nexfusion.morphe.Fingerprint

/*
 * Fingerprints for Life360 (com.life360.android.safetymapd).
 *
 * Life360's own namespace (`com.life360.*`) is stable and readable, and the methods below are
 * called across module boundaries inside the app, so their names survive R8. Those fingerprints
 * name the class and the method and leave the obfuscated parameter and return types to
 * `Life360Symbols.kt`, which resolves them from the APK at patch time.
 *
 * Nothing here spells out a default-package (obfuscated) class: the value types the entitlement
 * manager answers with, the membership tab, the tier enum and the flag evaluator are all resolved
 * dynamically, so a release that renames them keeps working instead of silently hooking nothing.
 */

// ---------------------------------------------------------------- CircleFeatures

internal object CircleFeaturesIsPremiumFingerprint : Fingerprint(
    definingClass = "Lcom/life360/model_store/base/localstore/CircleFeatures;",
    name = "isPremium",
    returnType = "Z",
    parameters = listOf(),
)

// ------------------------------------------------- FeatureSetEntitlementManager booleans
//
// Names are unique inside the manager and the method is public API to the rest of the app, so
// class + name is an exact match. `strings` narrows the collision surface without naming any
// obfuscated type: the boolean gates all consult the feature-set id enum the patch also resolves.

internal object FeatureSetIsAvailableFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "isAvailable",
    returnType = "Z",
)

internal object FeatureSetIsEnabledForAnyCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "isEnabledForAnyCircle",
    returnType = "Z",
)

internal object FeatureSetIsEnabledForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "isEnabledForCircle",
    returnType = "Z",
)

internal object FeatureSetIsOnVictimOnlyCollisionDispatchAvailableFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "isOnVictimOnlyCollisionDispatchAvailable",
    returnType = "Z",
)

internal object FeatureSetIsOnVictimOnlyPremiumSosAvailableFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "isOnVictimOnlyPremiumSosAvailable",
    returnType = "Z",
)

// ------------------------------------------- FeatureSetEntitlementManager numeric caps

internal object FeatureSetResolveGpsTrackerForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveGpsTrackerForCircle",
    returnType = "I",
)

internal object FeatureSetResolveLocationHistoryForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveLocationHistoryForCircle",
    returnType = "I",
)

internal object FeatureSetResolvePlaceAlertsForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolvePlaceAlertsForCircle",
    returnType = "I",
)

// ----------------------------------------------------------- per-SKU maps

internal object FeatureSetResolveLocationHistoryPerSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveLocationHistoryPerSkus",
    returnType = "Ljava/util/Map;",
)

internal object FeatureSetIsAvailableForPerSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "isAvailableForPerSkus",
    returnType = "Ljava/util/Map;",
)

internal object FeatureSetResolvePlaceAlertsPerSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolvePlaceAlertsPerSkus",
    returnType = "Ljava/util/Map;",
)

// ------------------------------------------- FeatureSetEntitlementManager object returns
//
// Return types are obfuscated value classes, so they are left unconstrained here and resolved in
// Life360Symbols.kt. The names are unique in this class, which makes class + name exact.

internal object FeatureSetResolveIdTheftReimbursementForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveIdTheftReimbursementForCircle",
)

internal object FeatureSetResolveStolenPhoneReimbursementForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveStolenPhoneReimbursementForCircle",
)

internal object FeatureSetResolveRoadsideAssistanceForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveRoadsideAssistanceForCircle",
)

internal object FeatureSetResolveSosEmergencyDispatchForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveSosEmergencyDispatchForCircle",
)

internal object FeatureSetResolveTileDevicePackageForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveTileDevicePackageForCircle",
)

internal object FeatureSetResolveIdTheftReimbursementPerSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveIdTheftReimbursementPerSkus",
    returnType = "Ljava/util/Map;",
)

internal object FeatureSetResolveStolenPhoneReimbursementPerSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveStolenPhoneReimbursementPerSkus",
    returnType = "Ljava/util/Map;",
)

internal object FeatureSetResolveRoadsideAssistancePerSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "resolveRoadsideAssistancePerSkus",
    returnType = "Ljava/util/Map;",
)

internal object FeatureSetSkuTileClassicFulfillmentsFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "skuTileClassicFulfillments",
    returnType = "Ljava/util/Map;",
)

// ------------------------------------------------------- DefaultMembershipUtil lambdas
//
// These are synthetic `$lambda$N` bridges. Their names are generated from the enclosing function,
// so they stay stable as long as the enclosing name does, and the enclosing names are readable.

internal object DefaultResolveLocationHistoryForCircleValueFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil;",
    name = "resolveLocationHistoryForCircle\$lambda\$1",
    returnType = "Ljava/lang/Integer;",
)

internal object DefaultResolveLocationHistoryPerSkusValueFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil;",
    name = "resolveLocationHistoryPerSkus\$lambda\$1",
    returnType = "Ljava/util/Map;",
)

internal object DefaultResolvePlaceAlertsForCircleValueFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil;",
    name = "resolvePlaceAlertsForCircle\$lambda\$2",
    returnType = "Ljava/lang/Integer;",
)

internal object DefaultResolvePlaceAlertsPerSkusValueFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil;",
    name = "resolvePlaceAlertsPerSkus\$lambda\$1",
    returnType = "Ljava/util/Map;",
)

internal object DefaultUserHasPremiumCircleValueFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil\$userHasPremiumCircle\$1;",
    name = "invoke",
    returnType = "Ljava/lang/Boolean;",
)

internal object PremiumCircleResolvePlaceAlertsForCircleValueFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/PremiumCircleUtilImpl;",
    name = "resolvePlaceAlertsForCircle\$lambda\$2",
    returnType = "Ljava/lang/Integer;",
)

// ------------------------------------------------ active SKU resolution

internal object DefaultActiveMappedSkuOrFreeFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil\$getActiveMappedSkuOrFree\$1;",
    name = "invoke",
)

internal object DefaultActiveSkuOrFreeFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil\$getActiveSkuOrFree\$1;",
    name = "invoke",
)

internal object DefaultIsActiveCircleFreeFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/DefaultMembershipUtil\$isActiveCircleFree\$1;",
    name = "invoke",
    returnType = "Ljava/lang/Boolean;",
)

internal object PremiumCircleActiveMappedSkuOrFreeFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/PremiumCircleUtilImpl\$getActiveMappedSkuOrFree\$1;",
    name = "invoke",
)

// --------------------------------------------------- FeatureSetEntitlementManager premium

internal object FeatureSetUserHasPremiumCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/FeatureSetEntitlementManager;",
    name = "userHasPremiumCircle",
    returnType = "Z",
)

// ------------------------------------------------------------- Membership tab
//
// The view class is obfuscated, so it is resolved dynamically (Life360Symbols.life360MembershipTab)
// and the patch hooks the found methods directly rather than through a Fingerprint.

// ------------------------------------------------------------- PurchasedSkuInfo

internal object PurchasedSkuInfoGetSkuFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/PurchasedSkuInfo;",
    name = "getSku",
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
)

internal object PurchasedSkuInfoGetProductIdFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/PurchasedSkuInfo;",
    name = "getProductId",
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
)

internal object PurchasedSkuInfoGetPeriodFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/PurchasedSkuInfo;",
    name = "getPeriod",
    returnType = "Lcom/life360/model_store/base/localstore/room/premium/PurchasePeriod;",
    parameters = listOf(),
)

internal object PurchasedSkuInfoGetPaymentStateFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/PurchasedSkuInfo;",
    name = "getPaymentState",
    returnType = "Lcom/life360/inapppurchase/PaymentState;",
    parameters = listOf(),
)

internal object PurchasedSkuInfoEntityGetProductIdFingerprint : Fingerprint(
    definingClass = "Lcom/life360/model_store/base/localstore/premium/PurchasedSkuInfoEntity;",
    name = "getProductId",
    returnType = "Ljava/lang/String;",
    parameters = listOf(),
)

// ------------------------------------------------------------------- Premium

internal object PremiumSkuInfoForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "skuInfoForCircle",
    returnType = "Lcom/life360/inapppurchase/PurchasedSkuInfo;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumSkuForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "skuForCircle",
    returnType = "Ljava/lang/String;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumGetSkuForProductIdFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "getSkuForProductId",
    returnType = "Ljava/lang/String;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumPaymentStateForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "paymentStateForCircle",
    returnType = "Lcom/life360/inapppurchase/PaymentState;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumPricesForSkuFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "pricesForSku",
    returnType = "Lcom/life360/inapppurchase/Prices;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumTrialForSkuFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "trialForSku",
    returnType = "Ljava/lang/Integer;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumAvailableProductsForSkuFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "availableProductsForSku",
    returnType = "Lcom/life360/inapppurchase/AvailableProductIds;",
    parameters = listOf("Ljava/lang/String;"),
)

internal object PremiumGetAvailableSkusFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "getAvailableSkus\$inapppurchase",
    returnType = "Ljava/util/Set;",
    parameters = listOf(),
)

internal object PremiumMembershipTierExperienceFingerprint : Fingerprint(
    definingClass = "Lcom/life360/inapppurchase/Premium;",
    name = "membershipTierExperience",
    returnType = "Lcom/life360/inapppurchase/MembershipTierExperience;",
    parameters = listOf(),
)

// ---------------------------------------------------------- CasperFeaturesCore

internal object FeaturesAccessGetIntForCircleFingerprint : Fingerprint(
    definingClass = "Lcom/life360/android/settings/features/internal/CasperFeaturesCore;",
    name = "getFlag",
    returnType = "I",
    parameters = listOf("Ljava/lang/String;"),
)

internal object FeaturesAccessGetIntFingerprint : Fingerprint(
    definingClass = "Lcom/life360/android/settings/features/internal/CasperFeaturesCore;",
    name = "getFlag",
    returnType = "I",
    parameters = listOf("Ljava/lang/String;", "Ljava/lang/String;"),
)

internal object FeaturesAccessIsEnabledFingerprint : Fingerprint(
    definingClass = "Lcom/life360/android/settings/features/internal/CasperFeaturesCore;",
    name = "isFeatureRecognized",
    returnType = "Z",
    parameters = listOf("Ljava/lang/String;"),
)

// --------------------------------------------------------------- Flag evaluator
//
// `FlagValueEvalFingerprint` used to spell out `Lunh;`, `Lxlh;`, `Lkvf;`, `Llvf;`. The evaluator
// is now discovered from the flag classes themselves: Life360Symbols.life360FlagEvaluator walks
// from an ad flag name up to the flag base that declares `getName()` and matches the only
// 4-argument method whose first parameter is that base's interface.
//
// `FlagNameFingerprint` used to point at `Lzmh;`. The name is now read reflectively from whichever
// flag object the evaluator was handed, and the evaluator is hooked first.
