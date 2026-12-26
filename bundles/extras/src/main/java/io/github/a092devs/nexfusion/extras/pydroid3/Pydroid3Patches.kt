package io.github.a092devs.nexfusion.extras.pydroid3

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.MenuItem
import io.github.a092devs.nexfusion.Patch
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XC_MethodReplacement
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.compat.XposedHelpers
import io.github.a092devs.nexfusion.morphe.AccessFlags
import io.github.a092devs.nexfusion.morphe.Fingerprint
import io.github.a092devs.nexfusion.morphe.InstructionLocation
import io.github.a092devs.nexfusion.morphe.Opcode
import io.github.a092devs.nexfusion.morphe.methodCall
import io.github.a092devs.nexfusion.morphe.opcode
import io.github.a092devs.nexfusion.patch

private val editorNavigationFingerprint = Fingerprint(
    strings = listOf("show_get_premium_side_nav"),
)

private val premiumUserFingerprint = Fingerprint(
    classFingerprint = editorNavigationFingerprint,
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "Z",
    parameters = emptyList(),
    filters = listOf(
        opcode(Opcode.IGET_BOOLEAN, InstructionLocation.MatchFirst()),
        opcode(Opcode.RETURN, InstructionLocation.MatchAfterImmediately()),
    ),
)

private val moreIdesMenuItemFingerprint = Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "V",
    parameters = listOf("L", "Landroid/view/MenuItem;"),
    strings = listOf("more_ide_promo"),
)

private val consentInfoUpdateFingerprint = Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "V",
    parameters = emptyList(),
    strings = listOf("onCreate"),
    filters = listOf(
        methodCall(
            definingClass = "Lcom/google/ads/consent/ConsentInformation;",
            parameters = listOf("[Ljava/lang/String;", "Lcom/google/ads/consent/ConsentInfoUpdateListener;"),
            returnType = "V",
        ),
    ),
)

private val enableFirebaseFingerprint = Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC),
    returnType = "V",
    parameters = listOf("Z"),
    strings = listOf("enableFirebase: "),
)

val UnlockPremiumPatch = patch(
    name = "Unlock premium",
    description = "Unlocks Pydroid 3 premium features and removes ads.",
    use = true,
) {
    runCatching {
        premiumUserFingerprint.hookMethod {
            before { param -> param.result = true }
        }
    }.onFailure { PatcherLog.info(it) { "Pydroid3: PremiumUser hook skipped" } }

    runCatching {
        moreIdesMenuItemFingerprint.hookMethod {
            before { param ->
                (param.args.getOrNull(1) as? MenuItem)?.isVisible = false
                param.result = null
            }
        }
    }.onFailure { PatcherLog.info(it) { "Pydroid3: MoreIdesMenuItem hook skipped" } }

    runCatching {
        consentInfoUpdateFingerprint.hookMethod {
            before { param -> param.result = null }
        }
    }.onFailure { PatcherLog.info(it) { "Pydroid3: ConsentInfoUpdate hook skipped" } }

    runCatching {
        val mobileAds = XposedHelpers.findClass("com.google.android.gms.ads.MobileAds", classLoader)
        for (m in mobileAds.declaredMethods) {
            if (m.name == "initialize") {
                XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(null))
            }
        }
    }.onFailure { PatcherLog.info(it) { "Pydroid3: MobileAds.initialize hook skipped" } }

    runCatching {
        val adView = XposedHelpers.findClass("com.google.android.gms.ads.BaseAdView", classLoader)
        for (m in adView.declaredMethods) {
            if (m.name == "loadAd") {
                XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(null))
            }
        }
    }.onFailure { PatcherLog.info(it) { "Pydroid3: BaseAdView.loadAd hook skipped" } }
}

val DisableTrackingPatch = patch(
    name = "Disable tracking",
    description = "Stops Firebase Analytics from collecting usage data.",
    use = true,
) {
    runCatching {
        enableFirebaseFingerprint.hookMethod {
            before { param ->
                if (param.args.isNotEmpty() && param.args[0] is Boolean) {
                    param.args[0] = false
                }
            }
        }
    }.onFailure { PatcherLog.info(it) { "Pydroid3: EnableFirebase hook skipped" } }
}

val AmoledThemePatch = patch(
    name = "AMOLED black",
    description = "Applies pure black AMOLED backgrounds dynamically when dark theme is active.",
    use = false,
) {
    val elevatedBlack = 0xFF0A0A0A.toInt()
    fun mapDarkSurface(color: Int): Int {
        if ((color ushr 24) != 0xFF) return color
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        val max = maxOf(r, g, b)
        if (max > 52 || max == 0) return color
        val min = minOf(r, g, b)
        if (max - min > 20) return color
        return if (max <= 32) Color.BLACK else elevatedBlack
    }

    fun isDark(res: android.content.res.Resources?): Boolean {
        val r = res ?: return false
        return (r.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    runCatching {
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onResume",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    if (!isDark(activity.resources)) return
                    activity.window?.apply {
                        setBackgroundDrawable(ColorDrawable(Color.BLACK))
                        decorView?.setBackgroundColor(Color.BLACK)
                        @Suppress("DEPRECATION")
                        statusBarColor = Color.BLACK
                        @Suppress("DEPRECATION")
                        navigationBarColor = Color.BLACK
                    }
                }
            },
        )

        XposedHelpers.findAndHookMethod(
            android.content.res.Resources::class.java,
            "getColor",
            Int::class.javaPrimitiveType,
            android.content.res.Resources.Theme::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!isDark(param.thisObject as? android.content.res.Resources)) return
                    val c = param.result as? Int ?: return
                    val mapped = mapDarkSurface(c)
                    if (mapped != c) param.result = mapped
                }
            },
        )

        @Suppress("DEPRECATION")
        XposedHelpers.findAndHookMethod(
            android.content.res.Resources::class.java,
            "getColor",
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!isDark(param.thisObject as? android.content.res.Resources)) return
                    val c = param.result as? Int ?: return
                    val mapped = mapDarkSurface(c)
                    if (mapped != c) param.result = mapped
                }
            },
        )

        io.github.a092devs.nexfusion.compat.XposedBridge.hookAllMethods(
            android.view.View::class.java,
            "setBackgroundColor",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val v = param.thisObject as? android.view.View ?: return
                    if (!isDark(v.resources)) return
                    val c = param.args.firstOrNull() as? Int ?: return
                    val mapped = mapDarkSurface(c)
                    if (mapped != c) param.args[0] = mapped
                }
            },
        )

        io.github.a092devs.nexfusion.compat.XposedBridge.hookAllMethods(
            ColorDrawable::class.java,
            "setColor",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val c = param.args.firstOrNull() as? Int ?: return
                    val mapped = mapDarkSurface(c)
                    if (mapped != c) param.args[0] = mapped
                }
            },
        )

        io.github.a092devs.nexfusion.compat.XposedBridge.hookAllMethods(
            android.graphics.drawable.GradientDrawable::class.java,
            "setColor",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val c = param.args.firstOrNull() as? Int ?: return
                    val mapped = mapDarkSurface(c)
                    if (mapped != c) param.args[0] = mapped
                }
            },
        )
    }.onFailure { PatcherLog.info(it) { "Pydroid3: AmoledTheme hook skipped" } }
}

val Pydroid3Patches: Array<Patch> = arrayOf(
    UnlockPremiumPatch,
    DisableTrackingPatch,
    AmoledThemePatch,
)
