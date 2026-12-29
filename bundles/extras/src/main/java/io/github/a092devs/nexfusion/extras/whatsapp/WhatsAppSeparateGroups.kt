@file:OptIn(org.luckypray.dexkit.annotations.DexKitExperimentalApi::class)

// Ported from cq61tech/WhatsPosed (GPL-3.0), a fork of Dev4Mod/WaEnhancer.
// https://github.com/cq61tech/WhatsPosed
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.whatsapp

import android.content.Context
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Filter
import io.github.a092devs.nexfusion.PatchExecutor
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.compat.XposedHelpers
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal object WhatsAppSeparateGroups {
    private const val CHATS = 200
    private const val GROUPS = 500

    @Volatile var enabled = false
    @Volatile private var tabs: List<Int> = emptyList()
    private val installed = AtomicBoolean(false)
    private val menuClassHooked = AtomicBoolean(false)
    private val tabInstances = ConcurrentHashMap<Int, WeakReference<Any>>()
    private val inIconTab = ThreadLocal.withInitial { false }
    @Volatile private var groupDrawableId = 0
    private val hookedNavClasses = ConcurrentHashMap.newKeySet<String>()
    private val hookedMenuMaxClasses = ConcurrentHashMap.newKeySet<String>()

    private fun raiseMenuMaxItemCount(menu: Menu, minCount: Int) {
        var cls: Class<*>? = menu.javaClass
        while (cls != null && cls != Any::class.java) {
            for (f in cls.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type != Int::class.javaPrimitiveType) continue
                val name = f.name.lowercase()
                if (name.contains("maxitem") || name.contains("max_item")) {
                    runCatching {
                        f.isAccessible = true
                        if (f.getInt(menu) < minCount) f.setInt(menu, minCount)
                    }
                }
            }
            cls = cls.superclass
        }
    }

    private fun ensureNavClassMaxItemsHooked(navCls: Class<*>) {
        var cls: Class<*>? = navCls
        while (cls != null && cls != android.view.ViewGroup::class.java && cls != Any::class.java) {
            if (hookedNavClasses.add(cls.name)) {
                runCatching {
                    val m = cls.getDeclaredMethod("getMaxItemCount")
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!enabled) return
                            val orig = param.result as? Int ?: 5
                            val needed = maxOf(orig, tabs.size, 6)
                            if (orig < needed) param.result = needed
                        }
                    })
                }
            }
            cls = cls.superclass
        }
    }

    private fun ensureMenuMaxItemsHooked(menu: Menu) {
        val needed = maxOf(tabs.size, 6)
        raiseMenuMaxItemCount(menu, needed)
        val menuCls = menu.javaClass
        if (hookedMenuMaxClasses.add(menuCls.name)) {
            runCatching {
                val addInternal = menuCls.declaredMethods.firstOrNull { m ->
                    m.name == "addInternal" && m.parameterTypes.size == 4
                }
                if (addInternal != null) {
                    XposedBridge.hookMethod(addInternal, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!enabled) return
                            val m = param.thisObject as? Menu ?: return
                            raiseMenuMaxItemCount(m, maxOf(tabs.size, m.size() + 2, 6))
                        }
                    })
                }
            }
        }
    }

    fun ensureGroupTabIcon(bar: ViewGroup) {
        if (!enabled) return
        ensureNavClassMaxItemsHooked(bar.javaClass)
        val menu = runCatching { bar.javaClass.getMethod("getMenu").invoke(bar) as? Menu }.getOrNull() ?: return
        ensureMenuMaxItemsHooked(menu)
        val item = menu.findItem(GROUPS) ?: return
        if (item.icon == null) {
            if (groupDrawableId > 0) {
                item.setIcon(groupDrawableId)
            } else {
                val fallback = menu.findItem(600)?.icon ?: menu.findItem(CHATS)?.icon
                if (fallback != null) item.icon = fallback.constantState?.newDrawable()?.mutate()
            }
        }
    }

    fun ensureHooked(patchExecutor: PatchExecutor, appContext: Context, classLoader: ClassLoader) {
        enabled = WhatsAppPrefs.getBool(appContext, "separate_groups", false)
        if (!enabled) return
        if (!installed.compareAndSet(false, true)) return

        runCatching {
            val commDrawableId = appContext.resources.getIdentifier("home_tab_communities_selector", "drawable", appContext.packageName)
                .takeIf { it > 0 }
                ?: appContext.resources.getIdentifier("ic_group", "drawable", appContext.packageName)
            groupDrawableId = commDrawableId

            // 1. Dynamically allow extra tabs in BottomNavigationView / NavigationBarView + runtime Menu subclasses
            val navClasses = listOfNotNull(
                XposedHelpers.findClassIfExists("com.google.android.material.navigation.NavigationBarView", classLoader),
                XposedHelpers.findClassIfExists("com.google.android.material.bottomnavigation.BottomNavigationView", classLoader),
            )
            for (navCls in navClasses) {
                ensureNavClassMaxItemsHooked(navCls)
                runCatching {
                    val getMenu = navCls.getMethod("getMenu")
                    XposedBridge.hookMethod(getMenu, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!enabled) return
                            val menu = param.result as? Menu ?: return
                            ensureMenuMaxItemsHooked(menu)
                            if (commDrawableId > 0) {
                                hookMenuAddOnce(menu.javaClass, commDrawableId)
                                menu.findItem(GROUPS)?.let { if (it.icon == null) it.setIcon(commDrawableId) }
                            }
                        }
                    })
                }
            }

            val bottomNavId = appContext.resources.getIdentifier("bottom_nav", "id", appContext.packageName)
            if (bottomNavId > 0) {
                XposedBridge.hookAllMethods(android.view.View::class.java, "onAttachedToWindow", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!enabled) return
                        val bar = param.thisObject as? ViewGroup ?: return
                        if (bar.id != bottomNavId) return
                        bar.post { ensureGroupTabIcon(bar) }
                        val tagKey = 0x4E465347 // 'NFSG'
                        if (bar.getTag(tagKey) == null) {
                            bar.setTag(tagKey, true)
                            bar.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                                if (enabled && v is ViewGroup) {
                                    ensureGroupTabIcon(v)
                                }
                            }
                        }
                    }
                })
            }

            // 2. Tab list order: insert GROUPS (500) right after CHATS
            val tabListMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_tab_list") {
                findMethod {
                    matcher {
                        usingNumbers(200, 300)
                        returnType("java.util.ArrayList")
                    }
                }.singleOrNull()
            }?.getMethodInstance(classLoader)

            if (tabListMethod != null) {
                XposedBridge.hookMethod(tabListMethod, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!enabled) return
                        @Suppress("UNCHECKED_CAST")
                        val list = param.result as? ArrayList<Int> ?: return
                        if (!list.contains(GROUPS)) {
                            list.add(if (list.isEmpty()) 0 else 1, GROUPS)
                        }
                        tabs = list.toList()
                    }
                })
            }

            // 3. Tab title for GROUPS (500)
            val tabNameMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_tab_name") {
                val adapterCls = findClass {
                    matcher { usingStrings("TabsPagerAdapter/getItem position=") }
                }.firstOrNull()
                adapterCls?.findMethod {
                    matcher {
                        returnType("java.lang.String")
                        paramTypes("int")
                        usingNumbers(200, 300, 400)
                    }
                }?.firstOrNull() ?: findMethod {
                    matcher {
                        returnType("java.lang.String")
                        paramTypes("int")
                        usingStrings(listOf("No tab title override for tab id: "), StringMatchType.Contains)
                    }
                }.firstOrNull()
            }?.getMethodInstance(classLoader)

            if (tabNameMethod != null) {
                val groupsId = appContext.resources.getIdentifier("groups", "string", appContext.packageName)
                val groupsTitle = if (groupsId > 0) runCatching { appContext.getString(groupsId) }.getOrNull() else null
                XposedBridge.hookMethod(tabNameMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!enabled) return
                        if (param.args.getOrNull(0) == GROUPS) {
                            param.result = groupsTitle ?: "Groups"
                        }
                    }
                })
            }

            // 4. Also hook iconTabMethod so Menu.add inside it sets the group icon immediately
            val callsDrawableId = appContext.resources.getIdentifier("home_tab_calls_selector", "drawable", appContext.packageName)
            val chatsDrawableId = appContext.resources.getIdentifier("home_tab_chats_selector", "drawable", appContext.packageName)
            if (commDrawableId > 0 && callsDrawableId > 0 && chatsDrawableId > 0) {
                val iconTabMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_icon_tab") {
                    findMethod {
                        matcher {
                            usingNumbers(commDrawableId, callsDrawableId, chatsDrawableId)
                        }
                    }.singleOrNull()
                }?.getMethodInstance(classLoader)
                if (iconTabMethod != null) {
                    XposedBridge.hookMethod(iconTabMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            inIconTab.set(true)
                        }
                        override fun afterHookedMethod(param: MethodHookParam) {
                            inIconTab.remove()
                        }
                    })
                }
            }

            // 5. Fragment instantiation & list filtering for ConversationsFragment
            val convFragCls = XposedHelpers.findClassIfExists("com.whatsapp.conversationslist.ConversationsFragment", classLoader)
            val getTabMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_get_tab") {
                findMethod {
                    matcher {
                        usingStrings(listOf("No HomeFragment mapping for community tab id:"), StringMatchType.Contains)
                    }
                }.firstOrNull()
            }?.getMethodInstance(classLoader)

            android.util.Log.i("NexFusion", "WhatsApp SeparateGroups targets: convFrag=${convFragCls != null} getTab=${getTabMethod != null} tabList=${tabListMethod != null} tabName=${tabNameMethod != null} iconId=$commDrawableId")
            if (convFragCls != null && getTabMethod != null) {
                XposedBridge.hookMethod(getTabMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!enabled) return
                        val pos = param.args.getOrNull(0) as? Int ?: return
                        val tabId = tabs.getOrNull(pos) ?: return
                        if (tabId == GROUPS || tabId == CHATS) {
                            runCatching {
                                param.result = convFragCls.getDeclaredConstructor().newInstance()
                            }
                        }
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!enabled) return
                        val pos = param.args.getOrNull(0) as? Int ?: return
                        val tabId = tabs.getOrNull(pos) ?: return
                        android.util.Log.i("NexFusion", "WhatsApp SeparateGroups getTab(pos=$pos, tabId=$tabId) -> ${param.result?.javaClass?.simpleName}")
                        param.result?.let { tabInstances[tabId] = WeakReference(it) }
                    }
                })

                val tabFragRawListMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_frag_raw_list") {
                    findMethod {
                        matcher {
                            declaredClass("com.whatsapp.conversationslist.ConversationsFragment", StringMatchType.Equals)
                            paramCount(0)
                            returnType("java.util.ArrayList")
                            addInvoke {
                                returnType("java.util.ArrayList")
                                paramCount(2)
                            }
                        }
                    }.firstOrNull()
                }?.getMethodInstance(classLoader)

                val tabFragListMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_frag_list") {
                    findMethod {
                        matcher {
                            declaredClass("com.whatsapp.conversationslist.ConversationsFragment", StringMatchType.Equals)
                            paramCount(0)
                            returnType("java.util.List")
                            addInvoke {
                                declaredClass("ChatListHiddenChatsDelegate", StringMatchType.Contains)
                            }
                        }
                    }.firstOrNull() ?: findMethod {
                        matcher {
                            declaredClass("com.whatsapp.conversationslist.ConversationsFragment", StringMatchType.Equals)
                            paramCount(0)
                            returnType("java.util.List")
                        }
                    }.firstOrNull()
                }?.getMethodInstance(classLoader)

                val listHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!enabled) return
                        val thiz = param.thisObject ?: return
                        val list = param.result as? List<*> ?: return
                        val tabId = resolveTabIdForFragment(thiz)
                        if (tabId != CHATS && tabId != GROUPS) return
                        val wantGroup = tabId == GROUPS
                        val firstItem = list.firstOrNull()
                        val sampleJid = firstItem?.let { resolveRawJidFromChatItem(it, 0) }
                        android.util.Log.i("NexFusion", "WhatsApp SeparateGroups filter(${param.method.name}) tabId=$tabId wantGroup=$wantGroup size=${list.size} firstCls=${firstItem?.javaClass?.name} sampleJid=$sampleJid")
                        param.result = FilteredChatList(wantGroup).apply { addAll(list.filterNotNull()) }
                    }
                }

                if (tabFragRawListMethod != null) {
                    android.util.Log.i("NexFusion", "WhatsApp SeparateGroups rawListMethod=${tabFragRawListMethod.declaringClass.name}#${tabFragRawListMethod.name}")
                    XposedBridge.hookMethod(tabFragRawListMethod, listHook)
                }
                if (tabFragListMethod != null) {
                    android.util.Log.i("NexFusion", "WhatsApp SeparateGroups listMethod=${tabFragListMethod.declaringClass.name}#${tabFragListMethod.name}")
                    XposedBridge.hookMethod(tabFragListMethod, listHook)
                }

                // Also hook concrete Filter.publishResults so live updates / filtering keep Groups & Chats separated
                val publishResultsMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_publish_results") {
                    findMethod {
                        matcher {
                            name = "publishResults"
                            paramTypes("java.lang.CharSequence", "android.widget.Filter\$FilterResults")
                        }
                    }.firstOrNull { m ->
                        val cls = m.declaredClass
                        cls != null && cls.fields.any { f ->
                            f.typeName.contains("Adapter") || f.typeName.contains("ConversationsFragment")
                        }
                    } ?: findMethod {
                        matcher {
                            name = "publishResults"
                            paramTypes("java.lang.CharSequence", "android.widget.Filter\$FilterResults")
                        }
                    }.firstOrNull()
                }?.getMethodInstance(classLoader)

                if (publishResultsMethod != null) {
                    XposedBridge.hookMethod(
                        publishResultsMethod,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!enabled) return
                                val results = param.args.getOrNull(1) ?: return
                                val values = runCatching { XposedHelpers.getObjectField(results, "values") as? List<*> }.getOrNull() ?: return
                                val filterObj = param.thisObject ?: return
                                val conv = resolveConversationsFragmentFromFilter(filterObj, convFragCls) ?: return
                                val tabId = resolveTabIdForFragment(conv)
                                if (tabId != CHATS && tabId != GROUPS) return
                                val wantGroup = tabId == GROUPS
                                val filtered = FilteredChatList(wantGroup).apply { addAll(values.filterNotNull()) }
                                runCatching {
                                    XposedHelpers.setObjectField(results, "values", filtered)
                                    XposedHelpers.setIntField(results, "count", filtered.size)
                                }
                            }
                        },
                    )
                }
            }

            // 6. Preserve the Chats (200) header (WhatsApp title/logo, Camera, Payments, no extra Search icon) on Groups (500)
            hookHomeHeaderPreservation(patchExecutor, classLoader)

            android.util.Log.i("NexFusion", "WhatsApp SeparateGroups hooked cleanly")
        }.onFailure {
            PatcherLog.info(it) { "WhatsApp SeparateGroups hook skipped" }
        }
    }

    private val inToolbarHeader = ThreadLocal.withInitial { false }

    private fun resolveTabIdForFragment(frag: Any): Int? {
        if (tabInstances[GROUPS]?.get() === frag) return GROUPS
        if (tabInstances[CHATS]?.get() === frag) return CHATS
        val tag = runCatching { XposedHelpers.callMethod(frag, "getTag") as? String }.getOrNull() ?: return null
        return when {
            tag.endsWith(":$GROUPS") -> {
                tabInstances[GROUPS] = WeakReference(frag)
                GROUPS
            }
            tag.endsWith(":$CHATS") -> {
                tabInstances[CHATS] = WeakReference(frag)
                CHATS
            }
            else -> null
        }
    }

    private fun hookHomeHeaderPreservation(patchExecutor: PatchExecutor, classLoader: ClassLoader) {
        val homeName = if (XposedHelpers.findClassIfExists("com.whatsapp.home.ui.HomeActivity", classLoader) != null) {
            "com.whatsapp.home.ui.HomeActivity"
        } else {
            "com.whatsapp.HomeActivity"
        }
        val homeCls = XposedHelpers.findClassIfExists(homeName, classLoader) ?: return

        val intFields = homeCls.declaredFields.filter {
            !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType
        }.onEach { it.isAccessible = true }

        val menuTabMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_home_menu_tab") {
            findMethod {
                matcher {
                    declaredClass(homeName, StringMatchType.Equals)
                    paramTypes("android.view.Menu")
                    returnType("void")
                    usingNumbers(CHATS)
                }
            }.firstOrNull()
        }?.getMethodInstance(classLoader)

        val spoofBefore: (XC_MethodHook.MethodHookParam) -> Unit = { param ->
            val thiz = param.thisObject
            if (enabled && thiz != null) {
                val changed = mutableListOf<java.lang.reflect.Field>()
                for (f in intFields) {
                    if (runCatching { f.getInt(thiz) }.getOrNull() == GROUPS) {
                        runCatching {
                            f.setInt(thiz, CHATS)
                            changed.add(f)
                        }
                    }
                }
                if (changed.isNotEmpty()) {
                    param.setObjectExtra("wa_sep_restored_fields", changed)
                }
            }
        }
        val spoofAfter: (XC_MethodHook.MethodHookParam) -> Unit = { param ->
            @Suppress("UNCHECKED_CAST")
            val changed = param.getObjectExtra("wa_sep_restored_fields") as? List<java.lang.reflect.Field>
            val thiz = param.thisObject
            if (changed != null && thiz != null) {
                for (f in changed) {
                    runCatching { f.setInt(thiz, GROUPS) }
                }
            }
        }

        val spoofTabFieldHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) = spoofBefore(param)
            override fun afterHookedMethod(param: MethodHookParam) = spoofAfter(param)
        }
        if (menuTabMethod != null) XposedBridge.hookMethod(menuTabMethod, spoofTabFieldHook)
        runCatching { XposedHelpers.findAndHookMethod(homeCls, "onCreateOptionsMenu", Menu::class.java, spoofTabFieldHook) }
        runCatching { XposedHelpers.findAndHookMethod(homeCls, "onPrepareOptionsMenu", Menu::class.java, spoofTabFieldHook) }

        val toolbarMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_home_toolbar") {
            findMethod {
                matcher {
                    declaredClass(homeName, StringMatchType.Equals)
                    paramCount(0)
                    returnType("void")
                    usingNumbers(CHATS)
                    addInvoke {
                        declaredClass("WDSToolbar", StringMatchType.Contains)
                    }
                }
            }.firstOrNull()
        }?.getMethodInstance(classLoader)

        val toolbarGetMethod = if (toolbarMethod != null) {
            patchExecutor.dexkit.getMethodDirectOrNull("wa_sep_home_toolbar_get") {
                val toolbarData = findMethod {
                    matcher {
                        declaredClass(homeName, StringMatchType.Equals)
                        paramCount(0)
                        returnType("void")
                        usingNumbers(CHATS)
                        addInvoke {
                            declaredClass("WDSToolbar", StringMatchType.Contains)
                        }
                    }
                }.firstOrNull()
                toolbarData?.invokes
                    ?.filter { it.name == "get" && it.paramCount == 0 }
                    ?.distinctBy { it.descriptor }
                    ?.drop(1)
                    ?.firstOrNull()
            }?.getMethodInstance(classLoader)
        } else null

        if (toolbarMethod != null) {
            XposedBridge.hookMethod(toolbarMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!enabled) return
                    val thiz = param.thisObject ?: return
                    val hasGroupTab = intFields.any { runCatching { it.getInt(thiz) }.getOrNull() == GROUPS }
                    if (hasGroupTab) {
                        inToolbarHeader.set(true)
                        spoofBefore(param)
                    }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    inToolbarHeader.remove()
                    spoofAfter(param)
                }
            })

            if (toolbarGetMethod != null) {
                XposedBridge.hookMethod(toolbarGetMethod, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (inToolbarHeader.get() && param.result == GROUPS) {
                            param.result = CHATS
                        }
                    }
                })
            }
        }
        android.util.Log.i("NexFusion", "WhatsApp SeparateGroups header: intFields=${intFields.size} menuMethod=${menuTabMethod?.name} toolbarMethod=${toolbarMethod?.name} toolbarGet=${toolbarGetMethod?.declaringClass?.name}")
    }

    private fun hookMenuAddOnce(menuCls: Class<*>, commDrawableId: Int) {
        if (!menuClassHooked.compareAndSet(false, true)) return
        XposedBridge.hookAllMethods(menuCls, "add", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!enabled || commDrawableId <= 0) return
                val itemId = param.args.getOrNull(1) as? Int ?: return
                if (itemId == GROUPS) {
                    (param.result as? MenuItem)?.setIcon(commDrawableId)
                }
            }
        })
    }

    private fun resolveConversationsFragmentFromFilter(filterObj: Any, convFragCls: Class<*>): Any? {
        var fCls: Class<*>? = filterObj.javaClass
        while (fCls != null && fCls != Any::class.java) {
            for (f in fCls.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                val v = runCatching { f.isAccessible = true; f.get(filterObj) }.getOrNull() ?: continue
                if (convFragCls.isInstance(v)) return v
                if (v is BaseAdapter || f.name.startsWith("this$")) {
                    var bCls: Class<*>? = v.javaClass
                    while (bCls != null && bCls != Any::class.java) {
                        for (bf in bCls.declaredFields) {
                            if (convFragCls.isAssignableFrom(bf.type)) {
                                val cand = runCatching { bf.isAccessible = true; bf.get(v) }.getOrNull()
                                if (convFragCls.isInstance(cand)) return cand
                            }
                        }
                        bCls = bCls.superclass
                    }
                }
            }
            fCls = fCls.superclass
        }
        return null
    }

    private class FilteredChatList(private val wantGroup: Boolean) : ArrayList<Any>() {
        override fun add(element: Any): Boolean =
            if (shouldInclude(element)) super.add(element) else true

        override fun add(index: Int, element: Any) {
            if (shouldInclude(element)) super.add(index, element)
        }

        override fun addAll(elements: Collection<Any>): Boolean {
            var changed = false
            for (e in elements) {
                if (shouldInclude(e) && super.add(e)) changed = true
            }
            return changed
        }

        private fun shouldInclude(item: Any): Boolean {
            val jid = resolveRawJidFromChatItem(item, depth = 0) ?: return !wantGroup
            val isGroup = jid.endsWith("@g.us") || jid.endsWith("@broadcast")
            return isGroup == wantGroup
        }
    }

    private fun resolveRawJidFromChatItem(item: Any, depth: Int): String? {
        if (depth > 2) return null
        // 1. Direct getJid() method on chat wrapper (e.g. LX/1mw;->getJid())
        runCatching {
            val m = item.javaClass.getMethod("getJid")
            val jidObj = m.invoke(item)
            val raw = jidObj?.let { WhatsAppToastsAndStatusHooks.extractRawJid(it) }
            if (!raw.isNullOrBlank()) return raw
        }
        // 2. Direct extractRawJid if item itself is a Jid
        WhatsAppToastsAndStatusHooks.extractRawJid(item)?.let { if (it.isNotBlank()) return it }

        var cls: Class<*>? = item.javaClass
        while (cls != null && cls != Any::class.java) {
            for (f in cls.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val t = f.type.name
                if (t.startsWith("java.") || t.startsWith("android.")) continue
                val v = runCatching { f.isAccessible = true; f.get(item) }.getOrNull() ?: continue
                WhatsAppToastsAndStatusHooks.extractRawJid(v)?.let { if (it.isNotBlank()) return it }
                if (depth < 2) {
                    resolveRawJidFromChatItem(v, depth + 1)?.let { return it }
                }
            }
            cls = cls.superclass
        }
        return null
    }
}
