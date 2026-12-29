// Ported from heval99/Heval-Morphe-Patches and kveld9/kveld-morphe-patches (GPL-3.0).
// https://github.com/heval99/Heval-Morphe-Patches
// https://git.kvkdns.org/kveld9/kveld-morphe-patches
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.brave

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.content.res.TypedArray
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.extras.common.installScreenshotBypass
import io.github.a092devs.nexfusion.patch
import org.luckypray.dexkit.DexKitBridge
import java.io.ByteArrayOutputStream
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

private object BraveRuntime {
    private val ntpFilteredPrefs = setOf(
        "brave.new_tab_page.show_background_image",
        "brave.new_tab_page.show_branded_background_image",
        "brave.new_tab_page.show_sponsored_images",
        "brave.brave_ads.sponsored.enabled",
        "brave.new_tab_page.show_stats",
        "brave.new_tab_page.show_sponsored_sites",
        "brave.today.enabled",
        "brave.today.opted_in",
        "brave.new_tab_page.show_brave_news",
    )

    private val promoDialogTags = setOf(
        "OpenYtInBraveDialogFragment",
        "BraveAdFreeCalloutDialogFragment",
    )

    fun isNtpBlockedPref(pref: String?): Boolean = pref != null && pref in ntpFilteredPrefs

    fun isPromoDialogTag(tag: Any?): Boolean = tag is String && tag in promoDialogTags

    fun withDexKit(appContext: Context, block: (DexKitBridge) -> Unit) {
        val apkPath = appContext.applicationInfo.sourceDir ?: return
        runCatching {
            DexKitBridge.create(apkPath).use(block)
        }.onFailure {
            PatcherLog.info(it) { "NexFusion Brave: DexKit scan skipped" }
        }
    }

    // ── UrlStripper (ported from heval99/Heval-Morphe-Patches) ─────────────────────────
    private val trackingExact = setOf(
        "gclid", "gbraid", "wbraid", "fbclid", "msclkid", "twclid", "dclid",
        "igshid", "mc_eid", "vero_id", "_openstat",
    )
    private val urlPattern = Pattern.compile("(?i)https?://[^\\s<>\"]+")

    fun sanitizeText(input: String?): String? {
        if (input.isNullOrEmpty()) return input
        val matcher = urlPattern.matcher(input)
        var out: StringBuilder? = null
        var copied = 0
        while (matcher.find()) {
            val end = trimTrailingPunctuation(input, matcher.start(), matcher.end())
            val url = input.substring(matcher.start(), end)
            val clean = sanitizeSingleUrl(url)
            if (clean == url) continue
            if (out == null) out = StringBuilder(input.length)
            out.append(input, copied, matcher.start()).append(clean)
            copied = end
        }
        return if (out == null) input else out.append(input, copied, input.length).toString()
    }

    private fun trimTrailingPunctuation(s: String, start: Int, end: Int): Int {
        var e = end
        while (e > start) {
            val c = s[e - 1]
            if (".,;:!?'\"]}>".indexOf(c) >= 0) {
                e--
            } else if (c == ')' && s.substring(start, e).count { it == ')' } > s.substring(start, e).count { it == '(' }) {
                e--
            } else {
                break
            }
        }
        return e
    }

    private fun sanitizeSingleUrl(url: String): String = runCatching {
        val hashIdx = url.indexOf('#')
        val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
        val beforeHash = if (hashIdx >= 0) url.substring(0, hashIdx) else url
        val queryIdx = beforeHash.indexOf('?')
        if (queryIdx < 0) return@runCatching url
        val base = beforeHash.substring(0, queryIdx)
        val query = beforeHash.substring(queryIdx + 1)
        if (query.isEmpty()) return@runCatching url
        val mediaHost = isSiMediaHost(base)
        val kept = StringBuilder()
        var removed = false
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodePercentOnce(if (eq >= 0) pair.substring(0, eq) else pair).trim().lowercase(Locale.ROOT)
            val isTracker = key.startsWith("utm_") || key in trackingExact || (key == "si" && mediaHost)
            if (isTracker) {
                removed = true
                continue
            }
            if (kept.isNotEmpty()) kept.append('&')
            kept.append(pair)
        }
        if (!removed) url else if (kept.isNotEmpty()) "$base?$kept$fragment" else "$base$fragment"
    }.getOrDefault(url)

    private fun isSiMediaHost(baseUrl: String): Boolean = runCatching {
        val h = (URI.create(baseUrl).host ?: return@runCatching false).lowercase(Locale.ROOT).trimEnd('.')
        h == "youtube.com" || h.endsWith(".youtube.com") ||
            h == "youtu.be" || h.endsWith(".youtu.be") ||
            h == "spotify.com" || h.endsWith(".spotify.com")
    }.getOrDefault(false)

    private fun decodePercentOnce(raw: String): String {
        if (raw.isEmpty() || ('%' !in raw && '+' !in raw)) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '+') {
                out.write(' '.code)
            } else if (c == '%' && i + 2 < raw.length) {
                val hi = Character.digit(raw[i + 1], 16)
                val lo = Character.digit(raw[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 2
                } else {
                    out.write('%'.code)
                }
            } else {
                val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(bytes, 0, bytes.size)
            }
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    // ── DisplayHelper (ported from heval99/Heval-Morphe-Patches) ───────────────────────
    @Suppress("DEPRECATION")
    fun applyMaxRefreshRate(window: Window?, supportedModes: List<*>?): Boolean {
        if (window == null || supportedModes.isNullOrEmpty()) return false
        return runCatching {
            val params = window.attributes
            val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { window.context.display }.getOrNull()
            } else {
                null
            } ?: window.windowManager.defaultDisplay
            val active = display?.mode
            val width = active?.physicalWidth ?: 0
            val height = active?.physicalHeight ?: 0
            var best = 0
            var bestRate = 0f
            for (item in supportedModes) {
                val mode = item as? Display.Mode ?: continue
                if (width > 0 && height > 0) {
                    val w = mode.physicalWidth
                    val h = mode.physicalHeight
                    if (!((w == width && h == height) || (w == height && h == width))) continue
                }
                if (mode.refreshRate > bestRate) {
                    bestRate = mode.refreshRate
                    best = mode.modeId
                }
            }
            if (best == 0) return@runCatching false
            if (params.preferredDisplayModeId != best) {
                params.preferredDisplayModeId = best
                window.attributes = params
            }
            true
        }.getOrDefault(false)
    }

    // ── Tab group predecessor selection (ported from kveld9/kveld-morphe-patches) ──────
    @Volatile private var modelMethodsCache: ModelMethods? = null
    @Volatile private var tabMethodsCache: TabMethods? = null

    private class ModelMethods(
        val modelClass: Class<*>,
        val isSessionRestoreInProgress: Method?,
        val isClosingAllTabs: Method?,
        val indexMethod: Method,
        val getTabAtMethod: Method,
        val setIndexMethod: Method,
        val getGroupIndicesMethod: Method,
    )

    private class TabMethods(
        val tabClass: Class<*>,
        val getIdMethod: Method,
        val getGroupIdMethod: Method,
    )

    private fun resolveModelMethods(modelClass: Class<*>): ModelMethods? {
        modelMethodsCache?.takeIf { it.modelClass == modelClass }?.let { return it }
        var isSessionRestore: Method? = null
        var isClosingAll: Method? = null
        var index: Method? = null
        var getTabAt: Method? = null
        var setIndex: Method? = null
        var getGroupIndices: Method? = null
        for (m in modelClass.methods) {
            val params = m.parameterTypes
            when (params.size) {
                0 -> when {
                    m.name == "isSessionRestoreInProgress" -> isSessionRestore = m
                    m.name == "isClosingAllTabs" -> isClosingAll = m
                    m.name == "index" && m.returnType == Int::class.javaPrimitiveType -> index = m
                }
                1 -> when {
                    params[0] == Int::class.javaPrimitiveType && m.name == "getTabAt" -> getTabAt = m
                    params[0] == Int::class.javaPrimitiveType && m.name == "setIndex" -> setIndex = m
                    m.name == "getTabGroupTabIndices" && m.returnType == IntArray::class.java -> getGroupIndices = m
                }
            }
        }
        if (index == null || getTabAt == null || setIndex == null || getGroupIndices == null) return null
        return ModelMethods(modelClass, isSessionRestore, isClosingAll, index, getTabAt, setIndex, getGroupIndices)
            .also { modelMethodsCache = it }
    }

    private fun resolveTabMethods(tabClass: Class<*>): TabMethods? {
        tabMethodsCache?.takeIf { it.tabClass == tabClass }?.let { return it }
        var getId: Method? = null
        var getGroupId: Method? = null
        for (m in tabClass.methods) {
            if (m.parameterTypes.isNotEmpty()) continue
            if (m.name == "getId" && m.returnType == Int::class.javaPrimitiveType) getId = m
            else if (m.name == "getTabGroupId") getGroupId = m
        }
        if (getId == null || getGroupId == null) return null
        return TabMethods(tabClass, getId, getGroupId).also { tabMethodsCache = it }
    }

    fun preselectPreviousTabInGroup(tabModelObj: Any?, tabsToClose: List<*>?) {
        if (tabModelObj == null || tabsToClose == null || tabsToClose.size != 1) return
        runCatching {
            val model = resolveModelMethods(tabModelObj.javaClass) ?: return
            if (model.isSessionRestoreInProgress?.invoke(tabModelObj) == true) return
            if (model.isClosingAllTabs?.invoke(tabModelObj) == true) return
            val currentIndex = (model.indexMethod.invoke(tabModelObj) as? Number)?.toInt() ?: return
            if (currentIndex < 0) return
            val currentTab = model.getTabAtMethod.invoke(tabModelObj, currentIndex) ?: return
            val closingTab = tabsToClose[0] ?: return
            val tab = resolveTabMethods(currentTab.javaClass) ?: return
            val currentTabId = (tab.getIdMethod.invoke(currentTab) as? Number)?.toInt() ?: return
            val closingTabId = (tab.getIdMethod.invoke(closingTab) as? Number)?.toInt() ?: return
            if (currentTabId != closingTabId) return
            val groupId = tab.getGroupIdMethod.invoke(currentTab) ?: return
            val groupIndices = model.getGroupIndicesMethod.invoke(tabModelObj, groupId) as? IntArray ?: return
            if (groupIndices.size < 2 || currentIndex <= groupIndices[0]) return
            val predecessorIndex = currentIndex - 1
            val predecessorTab = model.getTabAtMethod.invoke(tabModelObj, predecessorIndex) ?: return
            val predecessorGroupId = tab.getGroupIdMethod.invoke(predecessorTab)
            if (groupId != predecessorGroupId) return
            model.setIndexMethod.invoke(tabModelObj, predecessorIndex)
        }
    }
}

/**
 * Dynamic AMOLED dark theme grounded in Heval-Morphe-Patches's ThemeColorResolver hook
 * (static (Context, TypedValue) -> int) plus Material ElevationOverlayProvider, ColorUtils,
 * stateful ColorStateList, PopupWindow, and ColorFilter interception.
 */
private object BraveAmoledHelper {
    private val installed = AtomicBoolean(false)
    @Volatile private var isNight = false
    private val resolverNight = ThreadLocal<Boolean>()

    private fun isContextNight(context: Context?): Boolean {
        context ?: return isNight
        return runCatching {
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }.getOrDefault(isNight)
    }

    private fun remap(color: Int, night: Boolean = isNight): Int {
        if (!night || color == 0) return color
        val a = color ushr 24
        if (a < 180) return color
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        if (maxC == 0 || maxC > 80 || (maxC - minC) > 40) return color
        return color and 0xFF000000.toInt() // pure black across toolbars, cards, menus & settings
    }

    private fun remapColorStateList(csl: ColorStateList?): ColorStateList? {
        if (csl == null || !isNight) return csl
        val def = csl.defaultColor
        val mapped = remap(def)
        if (mapped == def) return csl
        return if (!csl.isStateful) {
            ColorStateList.valueOf(mapped)
        } else {
            runCatching {
                val statesField = ColorStateList::class.java.getDeclaredField("mStateSpecs").apply { isAccessible = true }
                val colorsField = ColorStateList::class.java.getDeclaredField("mColors").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val states = statesField.get(csl) as Array<IntArray>
                val colors = (colorsField.get(csl) as IntArray).clone()
                var changed = false
                for (i in colors.indices) {
                    val m = remap(colors[i])
                    if (m != colors[i]) {
                        colors[i] = m
                        changed = true
                    }
                }
                if (changed) ColorStateList(states, colors) else csl
            }.getOrDefault(ColorStateList.valueOf(mapped))
        }
    }

    private fun repaintDrawable(bg: Drawable?) {
        if (bg == null || !isNight) return
        when (bg) {
            is ColorDrawable -> {
                val orig = bg.color
                val mapped = remap(orig)
                if (mapped != orig) bg.color = mapped
            }
            is GradientDrawable -> {
                val orig = bg.color?.defaultColor ?: return
                val mapped = remap(orig)
                if (mapped != orig) bg.setColor(mapped)
            }
            is LayerDrawable -> {
                for (i in 0 until bg.numberOfLayers) repaintDrawable(bg.getDrawable(i))
            }
            is android.graphics.drawable.DrawableWrapper -> repaintDrawable(bg.drawable)
            is android.graphics.drawable.StateListDrawable -> repaintDrawable(bg.current)
        }
    }

    private fun repaintTree(view: View?, depth: Int) {
        if (view == null || depth > 28 || !isNight) return
        repaintDrawable(view.background)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) repaintTree(view.getChildAt(i), depth + 1)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyWindow(activity: Activity) {
        isNight = isContextNight(activity)
        if (!isNight) return
        val window = activity.window ?: return
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.setBackgroundColor(Color.BLACK)
        window.decorView.post { repaintTree(window.decorView, 0) }
    }

    @Suppress("DEPRECATION")
    private fun applyDialog(dialog: android.app.Dialog) {
        isNight = isContextNight(dialog.context)
        if (!isNight) return
        val window = dialog.window ?: return
        repaintDrawable(window.decorView.background)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.post { repaintTree(window.decorView, 0) }
    }

    fun install(context: Context, classLoader: ClassLoader) {
        isNight = isContextNight(context)
        if (!installed.compareAndSet(false, true)) return

        // 1. Heval-Morphe-Patches ThemeColorResolver hook: static (Context, TypedValue) -> int
        //    calling Context.getColor(int) — intercepts BOTH Material and Chromium attribute lookups.
        BraveRuntime.withDexKit(context) { bridge ->
            val resolvers = bridge.findMethod {
                matcher {
                    modifiers = Modifier.STATIC
                    returnType = "int"
                    paramCount = 2
                    paramTypes(null, "android.util.TypedValue")
                    addInvoke {
                        declaredClass = "android.content.Context"
                        name = "getColor"
                    }
                }
            }
            for (m in resolvers) {
                runCatching {
                    XposedBridge.hookMethod(
                        m.getMethodInstance(classLoader),
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val ctx = param.args.getOrNull(0) as? Context
                                resolverNight.set(isContextNight(ctx))
                            }
                            override fun afterHookedMethod(param: MethodHookParam) {
                                val night = resolverNight.get() == true
                                resolverNight.remove()
                                if (!night) return
                                val orig = param.result as? Int ?: return
                                val mapped = remap(orig, night = true)
                                if (mapped != orig) param.result = mapped
                            }
                        },
                    )
                }
            }
            android.util.Log.i("NexFusion", "Brave AMOLED ThemeColorResolver hooked ${resolvers.size} method(s)")
        }

        // 2. Disable Material You dynamic colors so wallpaper tinting does not override AMOLED black
        runCatching {
            val dcCls = classLoader.loadClass("com.google.android.material.color.DynamicColors")
            dcCls.declaredMethods
                .filter { Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType && it.parameterTypes.isEmpty() }
                .forEach { m ->
                    m.isAccessible = true
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = false
                        }
                    })
                }
        }

        // 3. ElevationOverlayProvider & ColorUtils.compositeColors (prevents elevated grays #272a32 / #363942)
        runCatching {
            val eop = classLoader.loadClass("com.google.android.material.elevation.ElevationOverlayProvider")
            for (name in arrayOf("compositeOverlayWithThemeSurfaceColorIfNeeded", "compositeOverlayIfNeeded", "compositeOverlay")) {
                XposedBridge.hookAllMethods(eop, name, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val orig = param.result as? Int ?: return
                        val mapped = remap(orig)
                        if (mapped != orig) param.result = mapped
                    }
                })
            }
        }
        runCatching {
            val cu = classLoader.loadClass("androidx.core.graphics.ColorUtils")
            XposedBridge.hookAllMethods(cu, "compositeColors", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val orig = param.result as? Int ?: return
                    val mapped = remap(orig)
                    if (mapped != orig) param.result = mapped
                }
            })
        }

        // 4. Activity / Dialog / PopupWindow / View / Drawable / ColorStateList / ColorFilter hooks
        XposedBridge.hookAllMethods(Activity::class.java, "onCreate", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                (param.thisObject as? Activity)?.let(::applyWindow)
            }
        })
        XposedBridge.hookAllMethods(Activity::class.java, "onResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                (param.thisObject as? Activity)?.let(::applyWindow)
            }
        })
        XposedBridge.hookAllMethods(android.app.Dialog::class.java, "show", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                (param.thisObject as? android.app.Dialog)?.let(::applyDialog)
            }
        })
        XposedBridge.hookAllMethods(android.widget.PopupWindow::class.java, "setBackgroundDrawable", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                repaintDrawable(param.args.getOrNull(0) as? Drawable)
            }
        })
        val popupRepaint = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!isNight) return
                val pw = param.thisObject as? android.widget.PopupWindow ?: return
                repaintDrawable(pw.background)
                pw.contentView?.let { cv ->
                    repaintTree(cv, 0)
                    cv.post { repaintTree(cv, 0) }
                }
            }
        }
        XposedBridge.hookAllMethods(android.widget.PopupWindow::class.java, "showAsDropDown", popupRepaint)
        XposedBridge.hookAllMethods(android.widget.PopupWindow::class.java, "showAtLocation", popupRepaint)
        XposedBridge.hookAllMethods(View::class.java, "onAttachedToWindow", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!isNight) return
                (param.thisObject as? View)?.let { repaintDrawable(it.background) }
            }
        })
        XposedBridge.hookAllMethods(Resources::class.java, "getColor", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val orig = param.result as? Int ?: return
                val mapped = remap(orig)
                if (mapped != orig) param.result = mapped
            }
        })
        XposedBridge.hookAllMethods(Resources::class.java, "getColorStateList", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val orig = param.result as? ColorStateList ?: return
                val mapped = remapColorStateList(orig)
                if (mapped !== orig) param.result = mapped
            }
        })
        XposedBridge.hookAllMethods(TypedArray::class.java, "getColor", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val orig = param.result as? Int ?: return
                val mapped = remap(orig)
                if (mapped != orig) param.result = mapped
            }
        })
        XposedBridge.hookAllMethods(TypedArray::class.java, "getColorStateList", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val orig = param.result as? ColorStateList ?: return
                val mapped = remapColorStateList(orig)
                if (mapped !== orig) param.result = mapped
            }
        })
        XposedBridge.hookAllMethods(View::class.java, "setBackgroundColor", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val orig = param.args.getOrNull(0) as? Int ?: return
                val mapped = remap(orig)
                if (mapped != orig) param.args[0] = mapped
            }
        })
        XposedBridge.hookAllMethods(View::class.java, "setBackground", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                repaintDrawable(param.args.getOrNull(0) as? Drawable)
            }
        })
        XposedBridge.hookAllMethods(View::class.java, "setBackgroundTintList", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val orig = param.args.getOrNull(0) as? ColorStateList ?: return
                val mapped = remapColorStateList(orig)
                if (mapped !== orig) param.args[0] = mapped
            }
        })
        runCatching {
            val ctor = ColorDrawable::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val orig = param.args.getOrNull(0) as? Int ?: return
                    val mapped = remap(orig)
                    if (mapped != orig) param.args[0] = mapped
                }
            })
        }
        XposedBridge.hookAllMethods(ColorDrawable::class.java, "setColor", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val orig = param.args.getOrNull(0) as? Int ?: return
                val mapped = remap(orig)
                if (mapped != orig) param.args[0] = mapped
            }
        })
        XposedBridge.hookAllMethods(GradientDrawable::class.java, "setColor", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                when (val arg = param.args.getOrNull(0)) {
                    is Int -> {
                        val mapped = remap(arg)
                        if (mapped != arg) param.args[0] = mapped
                    }
                    is ColorStateList -> {
                        val mapped = remapColorStateList(arg)
                        if (mapped !== arg) param.args[0] = mapped
                    }
                }
            }
        })
        XposedBridge.hookAllMethods(Drawable::class.java, "setTint", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val orig = param.args.getOrNull(0) as? Int ?: return
                val mapped = remap(orig)
                if (mapped != orig) param.args[0] = mapped
            }
        })
        XposedBridge.hookAllMethods(Drawable::class.java, "setTintList", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val orig = param.args.getOrNull(0) as? ColorStateList ?: return
                val mapped = remapColorStateList(orig)
                if (mapped !== orig) param.args[0] = mapped
            }
        })
        XposedBridge.hookAllMethods(Drawable::class.java, "setColorFilter", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val orig = param.args.getOrNull(0) as? Int ?: return
                val mapped = remap(orig)
                if (mapped != orig) param.args[0] = mapped
            }
        })
    }
}

val BraveAmoledTheme = patch(
    name = "AMOLED dark theme",
    description = "Replaces dark gray backgrounds and chrome surfaces with true black in dark mode.",
    use = false,
) {
    runCatching {
        BraveAmoledHelper.install(appContext, classLoader)
        PatcherLog.info { "NexFusion Brave: AMOLED dark theme hooked" }
    }.onFailure { PatcherLog.info(it) { "NexFusion Brave: AMOLED dark theme hook skipped" } }
}

val BraveDisableAds = patch(
    name = "Disable ads",
    description = "Hides sponsored new tab images and the Brave Rewards ads popup.",
    use = false,
) {
    BraveRuntime.withDexKit(appContext) { bridge ->
        val signup = bridge.findMethod {
            matcher {
                declaredClass = "org.chromium.chrome.browser.dialogs.BraveAdsSignupDialog"
                returnType = "boolean"
                paramCount = 0
                usingStrings("should_show_onboarding_dialog_view_counter")
            }
        }
        for (m in signup) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = false
                    }
                })
            }
        }
    }
    runCatching {
        val prefCls = classLoader.loadClass("org.chromium.components.prefs.PrefService")
        prefCls.declaredMethods.filter {
            !Modifier.isStatic(it.modifiers) &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == String::class.java
        }.forEach { getter ->
            getter.isAccessible = true
            XposedBridge.hookMethod(getter, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val key = param.args.getOrNull(0) as? String ?: return
                    if (key == "brave.new_tab_page.show_branded_background_image" ||
                        key == "brave.new_tab_page.show_sponsored_images" ||
                        key == "brave.brave_ads.sponsored.enabled"
                    ) {
                        param.result = false
                    }
                }
            })
        }
    }
}

val BraveTurnOffNews = patch(
    name = "Turn off Brave News",
    description = "Removes the Brave News feed from the new tab page and disables News by policy.",
    use = false,
) {
    BraveRuntime.withDexKit(appContext) { bridge ->
        val matches = bridge.findMethod {
            matcher {
                returnType = "boolean"
                usingStrings("brave.news.disabled_by_policy")
            }
        }
        for (m in matches) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                })
            }
        }
    }
}

val BraveCleanNewTab = patch(
    name = "Clean new tab",
    description = "Hides sponsored wallpapers, news feed, stats, and promo cards on the New Tab page.",
    use = false,
) {
    runCatching {
        val prefCls = classLoader.loadClass("org.chromium.components.prefs.PrefService")
        prefCls.declaredMethods.filter {
            !Modifier.isStatic(it.modifiers) &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == String::class.java
        }.forEach { getter ->
            getter.isAccessible = true
            XposedBridge.hookMethod(getter, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val key = param.args.getOrNull(0) as? String ?: return
                    if (BraveRuntime.isNtpBlockedPref(key)) param.result = false
                }
            })
        }
    }
}

val BraveHideShortcutTiles = patch(
    name = "Hide shortcut tiles",
    description = "Hides most-visited shortcut tiles on the New Tab page for a clean start page.",
    use = false,
) {
    runCatching {
        val prefCls = classLoader.loadClass("org.chromium.components.prefs.PrefService")
        prefCls.declaredMethods.filter {
            !Modifier.isStatic(it.modifiers) &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == String::class.java
        }.forEach { getter ->
            getter.isAccessible = true
            XposedBridge.hookMethod(getter, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val key = param.args.getOrNull(0) as? String ?: return
                    if (key == "show_top_sites" || key == "brave.new_tab_page.show_top_sites") {
                        param.result = false
                    }
                }
            })
        }
    }
}

val BraveStripTrackingParams = patch(
    name = "Strip tracking parameters",
    description = "Removes tracking parameters from links you copy or share in Brave.",
    use = false,
) {
    runCatching {
        XposedBridge.hookAllMethods(
            ClipboardManager::class.java,
            "setPrimaryClip",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val clip = param.args.getOrNull(0) as? ClipData ?: return
                    if (clip.itemCount == 0) return
                    val first = clip.getItemAt(0) ?: return
                    val text = first.text?.toString() ?: return
                    val clean = BraveRuntime.sanitizeText(text) ?: return
                    if (clean != text) {
                        param.args[0] = ClipData(clip.description, ClipData.Item(clean, first.htmlText))
                    }
                }
            },
        )
    }
    BraveRuntime.withDexKit(appContext) { bridge ->
        val builders = bridge.findMethod {
            matcher {
                modifiers = Modifier.STATIC
                returnType = "android.content.Intent"
                usingStrings("org.chromium.chrome.browser.share_origin")
            }
        }
        for (m in builders) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val intent = param.result as? Intent ?: return
                        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                        val clean = BraveRuntime.sanitizeText(text) ?: return
                        if (clean != text) intent.putExtra(Intent.EXTRA_TEXT, clean)
                    }
                })
            }
        }
    }
}

val BraveForceMaxRefreshRate = patch(
    name = "Force max refresh rate",
    description = "Runs Brave at your screen's highest refresh rate.",
    use = false,
) {
    BraveRuntime.withDexKit(appContext) { bridge ->
        val matches = bridge.findMethod {
            matcher {
                declaredClass = "org.chromium.ui.base.WindowAndroid"
                returnType = "void"
                paramTypes("float")
                usingStrings("Refresh rate not supported")
            }
        }
        for (m in matches) {
            runCatching {
                val method = m.getMethodInstance(classLoader)
                val owner = method.declaringClass
                val modesField = owner.declaredFields.firstOrNull { it.type == ArrayList::class.java }
                    ?.apply { isAccessible = true }
                val windowGetter = owner.declaredMethods.firstOrNull {
                    it.returnType == Window::class.java && it.parameterTypes.isEmpty()
                }?.apply { isAccessible = true }
                if (modesField != null && windowGetter != null) {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val obj = param.thisObject ?: return
                            val modes = modesField.get(obj) as? List<*> ?: return
                            val window = windowGetter.invoke(obj) as? Window ?: return
                            if (BraveRuntime.applyMaxRefreshRate(window, modes)) {
                                param.result = null
                            }
                        }
                    })
                }
            }
        }
    }
}

val BraveBlockMotionSensors = patch(
    name = "Block motion sensors",
    description = "Stops websites from reading your device's motion and orientation sensors.",
    use = false,
) {
    runCatching {
        val cls = classLoader.loadClass("org.chromium.device.sensors.PlatformSensorProvider")
        cls.getDeclaredMethod("hasSensorType", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .let {
                XposedBridge.hookMethod(it, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = false
                    }
                })
            }
        val nullMethod = cls.getDeclaredMethod("setSensorManagerToNullForTesting").apply { isAccessible = true }
        cls.getDeclaredMethod("create")
            .apply { isAccessible = true }
            .let {
                XposedBridge.hookMethod(it, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val provider = param.result ?: return
                        runCatching { nullMethod.invoke(provider) }
                    }
                })
            }
    }
}

val BraveStopBackgroundWakeups = patch(
    name = "Stop background wakeups",
    description = "Stops Brave background sync and periodic wakeups to save battery.",
    use = false,
) {
    BraveRuntime.withDexKit(appContext) { bridge ->
        val matches = bridge.findMethod {
            matcher {
                returnType = "boolean"
                paramCount = 0
                usingStrings("BackgroundSync.LaunchTask.PlayServicesAvailable")
            }
        }
        for (m in matches) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                })
            }
        }
    }
}

val BraveBlockTelemetry = patch(
    name = "Block telemetry",
    description = "Blocks Brave crash uploads, experiment seed downloads, and Play install referrer tracking.",
    use = false,
) {
    val noOp = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            param.result = null
        }
    }
    runCatching {
        val cls = classLoader.loadClass("org.chromium.chrome.browser.crash.MinidumpUploadServiceImpl")
        cls.getDeclaredMethod("tryUploadCrashDumpWithLocalId", String::class.java)
            .apply { isAccessible = true }
            .let { XposedBridge.hookMethod(it, noOp) }
    }
    runCatching {
        val cls = classLoader.loadClass("org.chromium.chrome.browser.crash.ChromeMinidumpUploadJobService")
        cls.getDeclaredMethod("onStartJob", android.app.job.JobParameters::class.java)
            .apply { isAccessible = true }
            .let {
                XposedBridge.hookMethod(it, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = false
                    }
                })
            }
    }
    runCatching {
        val cls = classLoader.loadClass("org.chromium.chrome.browser.referrer.BraveReferrer")
        cls.getDeclaredMethod("initReferrer").apply { isAccessible = true }
            .let { XposedBridge.hookMethod(it, noOp) }
    }
    BraveRuntime.withDexKit(appContext) { bridge ->
        val variations = bridge.findMethod {
            matcher {
                returnType = "java.net.HttpURLConnection"
                usingStrings("https://variations.brave.com/seed")
            }
        }
        for (m in variations) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.throwable = java.io.IOException("Blocked by NexFusion")
                    }
                })
            }
        }
    }
}

val BraveKeepAllTabsLoaded = patch(
    name = "Keep all tabs loaded",
    description = "Stops Brave from minimizing active tabs to the New Tab page after inactivity.",
    use = false,
) {
    BraveRuntime.withDexKit(appContext) { bridge ->
        val matches = bridge.findMethod {
            matcher {
                declaredClass = "org.chromium.chrome.browser.ChromeTabbedActivity"
                returnType = "boolean"
                paramCount = 0
                usingStrings("brave_new_tab_page_opening_screen", "brave_show_recent_tabs_snackbar")
            }
        }
        for (m in matches) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = false
                    }
                })
            }
        }
    }
}

val BraveStopPromoNotifications = patch(
    name = "Stop promo notifications",
    description = "Stops tips, rewards onboarding, and retention marketing notifications in Brave.",
    use = false,
) {
    val noOp = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            param.result = null
        }
    }
    runCatching {
        classLoader.loadClass("org.chromium.chrome.browser.notifications.scheduler.NotificationSchedulerTask")
            .getDeclaredMethod("schedule", Long::class.javaPrimitiveType, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.let { XposedBridge.hookMethod(it, noOp) }
    }
    runCatching {
        classLoader.loadClass("org.chromium.chrome.browser.dialogs.BraveAdsSignupDialog")
            .getDeclaredMethod("enqueueOnboardingNotificationNative")
            .apply { isAccessible = true }.let { XposedBridge.hookMethod(it, noOp) }
    }
    runCatching {
        classLoader.loadClass("org.chromium.chrome.browser.notifications.retention.RetentionNotificationPublisher")
            .getDeclaredMethod("onReceive", Context::class.java, Intent::class.java)
            .apply { isAccessible = true }.let { XposedBridge.hookMethod(it, noOp) }
    }
}

val BraveBlockPopupsRatings = patch(
    name = "Block popups & ratings",
    description = "Blocks Brave rating prompts, review requests, and promotional dialogs.",
    use = false,
) {
    BraveRuntime.withDexKit(appContext) { bridge ->
        val rateChecks = bridge.findMethod {
            matcher {
                returnType = "boolean"
                usingStrings("brave_rate_dont_show_again", "qa_force_rate_dialog")
            }
        }
        for (m in rateChecks) {
            runCatching {
                XposedBridge.hookMethod(m.getMethodInstance(classLoader), object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = false
                    }
                })
            }
        }
    }
    runCatching {
        val dialogCls = classLoader.loadClass("org.chromium.chrome.browser.BraveDialogFragment")
        dialogCls.declaredMethods.filter { m ->
            m.returnType == Void.TYPE && m.parameterTypes.size == 2 && m.parameterTypes[1] == String::class.java
        }.forEach { m ->
            m.isAccessible = true
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (BraveRuntime.isPromoDialogTag(param.args.getOrNull(1))) {
                        param.result = null
                    }
                }
            })
        }
    }
}

val BraveCloseTabInGroupOrder = patch(
    name = "Close tab in group order",
    description = "Selects the previous tab inside the same tab group when closing the active tab.",
    use = false,
) {
    runCatching {
        val modelCls = classLoader.loadClass("org.chromium.chrome.browser.tabmodel.TabCollectionTabModelImpl")
        modelCls.declaredMethods.filter { m ->
            val p = m.parameterTypes
            m.returnType == Void.TYPE && p.size == 6 &&
                p[0] == List::class.java &&
                p[1].name == "org.chromium.chrome.browser.tab.Tab" &&
                p[2] == Int::class.javaPrimitiveType &&
                p[3] == Boolean::class.javaPrimitiveType &&
                p[4] == Int::class.javaPrimitiveType &&
                p[5] == Int::class.javaPrimitiveType
        }.forEach { m ->
            m.isAccessible = true
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    BraveRuntime.preselectPreviousTabInGroup(param.thisObject, param.args.getOrNull(0) as? List<*>)
                }
            })
        }
    }
}

val BraveAllowScreenshots = patch(
    name = "Allow screenshots",
    description = "Removes FLAG_SECURE so you can take screenshots and record screens in Incognito and Playlist.",
    use = false,
) {
    runCatching {
        installScreenshotBypass("Brave", classLoader)
    }.onFailure {
        PatcherLog.info(it) { "NexFusion Brave: Allow screenshots hook skipped" }
    }
}

val BravePatches = arrayOf(
    BraveAmoledTheme,
    BraveDisableAds,
    BraveTurnOffNews,
    BraveCleanNewTab,
    BraveHideShortcutTiles,
    BraveStripTrackingParams,
    BraveForceMaxRefreshRate,
    BraveBlockMotionSensors,
    BraveStopBackgroundWakeups,
    BraveBlockTelemetry,
    BraveKeepAllTabsLoaded,
    BraveStopPromoNotifications,
    BraveBlockPopupsRatings,
    BraveCloseTabInGroupOrder,
    BraveAllowScreenshots,
)
