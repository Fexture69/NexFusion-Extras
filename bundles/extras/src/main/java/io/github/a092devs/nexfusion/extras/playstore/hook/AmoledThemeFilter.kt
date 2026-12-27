// Ported from hxreborn/playstore-adblock (GPL-3.0).
// https://github.com/hxreborn/playstore-adblock
// Copyright (C) 2026 hxreborn and contributors
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.playstore.hook

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.compat.XposedHelpers

internal object AmoledThemeFilter {
    fun install(appContext: Application) {
        fun isNightMode(res: Resources? = appContext.resources): Boolean {
            return runCatching {
                val r = res ?: appContext.resources ?: return false
                (r.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            }.getOrDefault(false)
        }

        XposedBridge.hookAllMethods(
            Activity::class.java,
            "onPostCreate",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    if (!isNightMode(activity.resources) && !isNightMode()) return
                    val window = activity.window ?: return
                    window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
                    @Suppress("DEPRECATION")
                    runCatching {
                        window.statusBarColor = Color.BLACK
                        window.navigationBarColor = Color.BLACK
                    }
                }
            },
        )

        runCatching {
            val paintSetColorInt = XposedHelpers.findMethodExact(
                Paint::class.java,
                "setColor",
                Int::class.javaPrimitiveType,
            )
            XposedBridge.hookMethod(
                paintSetColorInt,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isNightMode()) return
                        val color = param.args[0] as? Int ?: return
                        val mapped = mapOpaqueDarkSurface(color) ?: return
                        param.args[0] = mapped
                    }
                },
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val paintSetColorLong = XposedHelpers.findMethodExact(
                    Paint::class.java,
                    "setColor",
                    Long::class.javaPrimitiveType,
                )
                XposedBridge.hookMethod(
                    paintSetColorLong,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!isNightMode()) return
                            val colorLong = param.args[0] as? Long ?: return
                            if (!Color.isSrgb(colorLong)) return
                            val mapped = mapOpaqueDarkSurface(Color.toArgb(colorLong)) ?: return
                            param.args[0] = Color.pack(mapped)
                        }
                    },
                )
            }
        }

        runCatching {
            XposedBridge.hookAllConstructors(
                ColorDrawable::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isNightMode()) return
                        val color = param.args.firstOrNull() as? Int ?: return
                        val mapped = mapDarkSurface(color)
                        if (mapped != color) param.args[0] = mapped
                    }
                },
            )
        }

        XposedBridge.hookMethod(
            XposedHelpers.findMethodExact(
                Resources::class.java,
                "getColor",
                Int::class.javaPrimitiveType,
                Resources.Theme::class.java,
            ),
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val res = param.thisObject as? Resources
                    if (!isNightMode(res) && !isNightMode()) return
                    val color = param.result as? Int ?: return
                    val mapped = mapDarkSurface(color)
                    if (mapped != color) {
                        param.result = mapped
                    }
                }
            },
        )

        runCatching {
            @Suppress("DEPRECATION")
            XposedBridge.hookMethod(
                XposedHelpers.findMethodExact(
                    Resources::class.java,
                    "getColor",
                    Int::class.javaPrimitiveType,
                ),
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val res = param.thisObject as? Resources
                        if (!isNightMode(res) && !isNightMode()) return
                        val color = param.result as? Int ?: return
                        val mapped = mapDarkSurface(color)
                        if (mapped != color) {
                            param.result = mapped
                        }
                    }
                },
            )
        }

        runCatching {
            XposedBridge.hookAllMethods(
                View::class.java,
                "setBackgroundColor",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        if (!isNightMode(view.resources) && !isNightMode()) return
                        val color = param.args.firstOrNull() as? Int ?: return
                        val mapped = mapDarkSurface(color)
                        if (mapped != color) param.args[0] = mapped
                    }
                },
            )
        }

        runCatching {
            XposedBridge.hookAllMethods(
                ColorDrawable::class.java,
                "setColor",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isNightMode()) return
                        val color = param.args.firstOrNull() as? Int ?: return
                        val mapped = mapDarkSurface(color)
                        if (mapped != color) param.args[0] = mapped
                    }
                },
            )
        }

        runCatching {
            XposedBridge.hookAllMethods(
                GradientDrawable::class.java,
                "setColor",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isNightMode()) return
                        val color = param.args.firstOrNull() as? Int ?: return
                        val mapped = mapDarkSurface(color)
                        if (mapped != color) param.args[0] = mapped
                    }
                },
            )
        }

        PatcherLog.info { "PlayStore: AmoledThemeFilter installed" }
    }

    private fun mapOpaqueDarkSurface(color: Int): Int? {
        if ((color ushr 24) != 0xFF) return null
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        val max = maxOf(r, g, b)
        if (max == 0 || max > 52) return null
        val min = minOf(r, g, b)
        if (max - min > 14) return null
        return Color.BLACK
    }

    private fun mapDarkSurface(color: Int): Int {
        if ((color ushr 24) != 0xFF) return color
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        val max = maxOf(r, g, b)
        if (max > 52 || max == 0) return color
        val min = minOf(r, g, b)
        if (max - min > 20) return color
        return Color.BLACK
    }
}
