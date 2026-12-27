// Ported from WaggBR/Wagg13Patch_Morphe (GPL-3.0).
// https://github.com/WaggBR/Wagg13Patch_Morphe
// Copyright (C) 2026 Wagg13
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.tdm

import android.view.View
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XC_MethodReplacement
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.compat.XposedHelpers
import io.github.a092devs.nexfusion.morphe.findMethodDirect
import io.github.a092devs.nexfusion.patch

private val isPremiumMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "boolean"
            paramCount = 0
            usingStrings("premium_until")
        }
    }.firstOrNull() ?: findMethod {
        matcher {
            declaredClass = "rf.l"
            name = "m"
            returnType = "boolean"
            paramCount = 0
        }
    }.firstOrNull() ?: error("TDM: isPremium method not found")
}

private val shouldShowAdsMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "boolean"
            paramCount = 0
            usingStrings("adFreeUntil")
        }
    }.firstOrNull() ?: findMethod {
        matcher {
            declaredClass = "rf.l"
            name = "a"
            returnType = "boolean"
            paramCount = 0
        }
    }.firstOrNull() ?: error("TDM: shouldShowAds method not found")
}

private val subscriptionScreenStateMethod = findMethodDirect {
    findMethod {
        matcher {
            declaredClass = "com.tdm.manager.activity.SubscriptionActivity"
            returnType = "void"
            paramTypes("boolean")
        }
    }.firstOrNull() ?: error("TDM: SubscriptionActivity state method not found")
}

private val telemetryInitMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "void"
            paramTypes("com.tdm.manager.App")
        }
    }.firstOrNull { m ->
        m.declaredClass?.methods?.any {
            it.returnTypeName == "void" &&
                it.paramTypeNames == listOf("java.lang.String", "org.json.JSONObject")
        } == true
    } ?: error("TDM: telemetryInit method not found")
}

private val telemetryLogMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "void"
            paramTypes("java.lang.String", "org.json.JSONObject")
        }
    }.firstOrNull { m ->
        m.declaredClass?.methods?.any {
            it.returnTypeName == "void" &&
                it.paramTypeNames == listOf("com.tdm.manager.App")
        } == true
    } ?: error("TDM: telemetryLog method not found")
}

private val entitlementRequestMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "org.json.JSONObject"
            paramTypes("java.lang.String", "org.json.JSONObject")
            declaredClass {
                usingStrings("https://devmax.app/tdm/dashboard/api/entitlement/")
            }
        }
    }.firstOrNull() ?: error("TDM: entitlementRequest method not found")
}

private val clockTolerantTlsInstallMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "void"
            paramCount = 0
            usingStrings("http://")
            declaredClass {
                usingStrings("X509TrustManager")
            }
        }
    }.firstOrNull() ?: findMethod {
        matcher {
            declaredClass = "ld.b"
            name = "e"
            returnType = "void"
            paramCount = 0
        }
    }.firstOrNull() ?: error("TDM: clockTolerantTlsInstall method not found")
}

val TdmUnlockPremiumPatch = patch(
    name = "Unlock Premium",
    description = "Marks you as Premium — no ads, no purchase prompts, and keeps SubscriptionActivity in Premium state.",
    use = false,
) {
    runCatching {
        ::isPremiumMethod.hookMethod(XC_MethodReplacement.returnConstant(true))
    }.onFailure {
        runCatching {
            val cls = XposedHelpers.findClass("rf.l", classLoader)
            XposedHelpers.findAndHookMethod(cls, "m", XC_MethodReplacement.returnConstant(true))
        }.onFailure { err -> PatcherLog.error(err) { "TDM: Unlock Premium failed" } }
    }

    runCatching {
        ::subscriptionScreenStateMethod.hookMethod(
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isNotEmpty() && param.args[0] is Boolean) {
                        param.args[0] = true
                    }
                }
            },
        )
    }.onFailure {
        PatcherLog.info(it) { "TDM: SubscriptionActivity state hook skipped" }
    }
}

val TdmRemoveAdsPatch = patch(
    name = "Remove ads",
    description = "Disables ad display checks, UMP consent form, and AdMob SDK loading.",
    use = false,
) {
    runCatching {
        ::shouldShowAdsMethod.hookMethod(XC_MethodReplacement.returnConstant(false))
    }.onFailure {
        runCatching {
            val cls = XposedHelpers.findClass("rf.l", classLoader)
            XposedHelpers.findAndHookMethod(cls, "a", XC_MethodReplacement.returnConstant(false))
        }.onFailure { err -> PatcherLog.error(err) { "TDM: Remove ads failed" } }
    }

    fun blockMethods(className: String, vararg methodNames: String) {
        val cls = XposedHelpers.findClassIfExists(className, classLoader) ?: return
        for (name in methodNames) {
            runCatching {
                XposedBridge.hookAllMethods(
                    cls,
                    name,
                    object : XC_MethodReplacement() {
                        override fun replaceHookedMethod(param: MethodHookParam): Any? {
                            (param.thisObject as? View)?.visibility = View.GONE
                            return when (name) {
                                "canRequestAds", "isPrivacyOptionsRequired" -> false
                                else -> null
                            }
                        }
                    },
                )
            }
        }
    }

    blockMethods("com.google.android.gms.ads.MobileAds", "initialize")
    blockMethods("com.google.android.gms.ads.BaseAdView", "loadAd")
    blockMethods("com.google.android.gms.ads.AdView", "loadAd")
    blockMethods("com.google.android.gms.ads.interstitial.InterstitialAd", "load", "show")
    blockMethods("com.google.android.gms.ads.rewarded.RewardedAd", "load", "show")
    blockMethods("com.google.android.gms.ads.appopen.AppOpenAd", "load", "show")
    blockMethods("com.google.android.ump.UserMessagingPlatform", "loadAndShowConsentFormIfRequired")
}

val TdmDisableTelemetryPatch = patch(
    name = "Disable telemetry",
    description = "Stops the app sending usage data and entitlement pings to devmax.app.",
    use = false,
) {
    runCatching {
        ::telemetryInitMethod.hookMethod(XC_MethodReplacement.DO_NOTHING)
    }.onFailure {
        runCatching {
            val cls = XposedHelpers.findClass("ce.x", classLoader)
            val appCls = XposedHelpers.findClass("com.tdm.manager.App", classLoader)
            XposedHelpers.findAndHookMethod(cls, "j", appCls, XC_MethodReplacement.DO_NOTHING)
        }
    }

    runCatching {
        ::telemetryLogMethod.hookMethod(XC_MethodReplacement.DO_NOTHING)
    }.onFailure {
        runCatching {
            val cls = XposedHelpers.findClass("ce.x", classLoader)
            val jsonCls = XposedHelpers.findClass("org.json.JSONObject", classLoader)
            XposedHelpers.findAndHookMethod(cls, "n", String::class.java, jsonCls, XC_MethodReplacement.DO_NOTHING)
        }
    }

    runCatching {
        ::entitlementRequestMethod.hookMethod(XC_MethodReplacement.returnConstant(null))
    }.onFailure {
        runCatching {
            val cls = XposedHelpers.findClass("dd.j", classLoader)
            val jsonCls = XposedHelpers.findClass("org.json.JSONObject", classLoader)
            XposedHelpers.findAndHookMethod(cls, "g", String::class.java, jsonCls, XC_MethodReplacement.returnConstant(null))
        }
    }
}

val TdmStrictTlsPatch = patch(
    name = "Strict TLS",
    description = "Disables TDM's clock-tolerant X509TrustManager override.",
    use = false,
) {
    runCatching {
        ::clockTolerantTlsInstallMethod.hookMethod(XC_MethodReplacement.DO_NOTHING)
    }.onFailure {
        runCatching {
            val cls = XposedHelpers.findClass("ld.b", classLoader)
            XposedHelpers.findAndHookMethod(cls, "e", XC_MethodReplacement.DO_NOTHING)
        }.onFailure { err -> PatcherLog.error(err) { "TDM: Strict TLS failed" } }
    }
}

val TdmPatches = arrayOf(
    TdmUnlockPremiumPatch,
    TdmRemoveAdsPatch,
    TdmDisableTelemetryPatch,
    TdmStrictTlsPatch,
)
