// Ported from awesome-vaibhav-07/Crunchyroll-Evolved (GPL-3.0).
// https://github.com/awesome-vaibhav-07/Crunchyroll-Evolved
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.crunchyroll

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * Episode Dub/Sub availability indicators on ShowPage episode thumbnails
 * and Next Episode cards on WatchScreen, ported from Crunchyroll-Evolved v1.5.0–v1.6.2.
 */
object CrunchyrollDubSubBadges {

    const val AVAIL_UNKNOWN = -1
    const val AVAIL_NEITHER = 0
    const val AVAIL_DUB = 1
    const val AVAIL_SUB = 2

    private const val TAG_EPISODE_BADGE = 0x7F0B7810
    private const val TAG_EPISODE_POS = 0x7F0B7811
    private const val TAG_NEXT_EP_LANG_LABEL = 0x7F0B7812
    private const val TAG_NEXT_EP_LANG_KEY = 0x7F0B7813
    private const val TAG_NEXT_EP_LAYOUT_WIRED = 0x7F0B7814

    private val DUB_WORD_PATTERN = Pattern.compile("\\bdub(bed|s)?\\b", Pattern.CASE_INSENSITIVE)
    private val SUB_WORD_PATTERN = Pattern.compile("\\bsub(titled|titles|s)?\\b", Pattern.CASE_INSENSITIVE)

    private val availabilityCache = LruCache<String, Int>(512)
    private val rvPosMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val rvAdapterMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val adapterGetItemCache = ConcurrentHashMap<Class<*>, Method>()
    private val adapterListCache = ConcurrentHashMap<Class<*>, Method>()
    private val modelFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()

    private fun dp(ctx: Context, v: Float): Int =
        (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun updateEpisodeDubSubIndicator(rv: ViewGroup, itemView: View) {
        val pos = resolveAdapterPosition(rv, itemView)
        if (pos < 0) {
            clearEpisodeDubSubIndicator(itemView)
            return
        }
        val prevPos = itemView.getTag(TAG_EPISODE_POS) as? Int
        if (prevPos == pos) return
        val model = resolveAdapterItem(rv, pos) ?: run {
            clearEpisodeDubSubIndicator(itemView)
            return
        }
        val clsName = model.javaClass.name
        if (clsName.contains("HeaderAsset") || clsName.contains("SeasonHeader") ||
            clsName.contains("SeasonNavigator") || clsName.contains("AssetsToolsHeader")
        ) {
            clearEpisodeDubSubIndicator(itemView)
            itemView.setTag(TAG_EPISODE_POS, pos)
            return
        }
        val flags = resolveAvailabilityCached(model)
        if (applyBadgeToThumbnail(itemView, flags)) {
            itemView.setTag(TAG_EPISODE_POS, pos)
        }
    }

    private fun clearEpisodeDubSubIndicator(itemView: View) {
        val thumb = findEpisodeThumbnail(itemView) ?: return
        val existing = thumb.getTag(TAG_EPISODE_BADGE) as? DubSubBadgeDrawable ?: return
        runCatching { thumb.overlay.remove(existing) }
        thumb.setTag(TAG_EPISODE_BADGE, null)
        thumb.invalidate()
    }

    private fun applyBadgeToThumbnail(itemView: View, flags: Int): Boolean {
        val thumb = findEpisodeThumbnail(itemView) ?: return false
        val existing = thumb.getTag(TAG_EPISODE_BADGE) as? DubSubBadgeDrawable
        if (flags <= AVAIL_NEITHER) {
            if (existing != null) {
                runCatching { thumb.overlay.remove(existing) }
                thumb.setTag(TAG_EPISODE_BADGE, null)
                thumb.invalidate()
            }
            return true
        }
        val ctx = thumb.context ?: return false
        val badge = existing ?: DubSubBadgeDrawable(ctx, flags).also {
            thumb.setTag(TAG_EPISODE_BADGE, it)
            runCatching { thumb.overlay.add(it) }.onFailure { return false }
        }
        if (badge.flags != flags) {
            badge.flags = flags
        }
        val w = thumb.width
        val h = thumb.height
        if (w <= 0 || h <= 0) {
            thumb.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    if (v.width > 0 && v.height > 0) {
                        v.removeOnLayoutChangeListener(this)
                        applyBadgeToThumbnail(itemView, flags)
                    }
                }
            })
            return false
        }
        val bw = badge.intrinsicWidth
        val bh = badge.intrinsicHeight
        val margin = dp(ctx, 5f)
        val left = margin
        val bottom = (h - margin).coerceAtLeast(bh + margin)
        val top = (bottom - bh).coerceAtLeast(0)
        badge.setBounds(left, top, left + bw, top + bh)
        thumb.invalidate()
        return true
    }

    fun updateNextEpisodeLangLabel(ctx: Context, rv: ViewGroup, card: View) {
        runCatching {
            val pos = resolveAdapterPosition(rv, card)
            if (pos < 0) {
                hideNextEpisodeLangLabel(card)
                return
            }
            val model = resolveAdapterItem(rv, pos) ?: run {
                hideNextEpisodeLangLabel(card)
                return
            }
            val clsName = model.javaClass.name
            if (clsName.contains("HeaderAsset") || clsName.contains("SeasonHeader") ||
                clsName.contains("SeasonNavigator") || clsName.contains("AssetsToolsHeader")
            ) {
                hideNextEpisodeLangLabel(card)
                return
            }
            val flags = resolveAvailabilityCached(model)
            val displayText = formatAvailabilityBody(flags)
            if (displayText == null) {
                hideNextEpisodeLangLabel(card)
                return
            }
            val titleTv = findNextEpisodeTitleView(ctx, card)
            val thumb = findEpisodeThumbnail(card)
            if (titleTv == null || card.width <= 0 || card.height <= 0 ||
                titleTv.width <= 0 || titleTv.height <= 0
            ) {
                wireCardLayoutListener(ctx, rv, card)
                return
            }
            val cardLoc = IntArray(2)
            val titleLoc = IntArray(2)
            card.getLocationInWindow(cardLoc)
            titleTv.getLocationInWindow(titleLoc)
            val titleLeftInCard = (titleLoc[0] - cardLoc[0]) + titleTv.totalPaddingLeft
            val titleTopInCard = titleLoc[1] - cardLoc[1]
            val titleTextBottomInCard = if (titleTv.layout != null && titleTv.lineCount > 0) {
                titleTopInCard + titleTv.totalPaddingTop + titleTv.layout.getLineBottom(titleTv.lineCount - 1)
            } else {
                titleTopInCard + titleTv.height - titleTv.totalPaddingBottom
            }
            var labelLeft = titleLeftInCard
            if (thumb != null && thumb.width > 0) {
                val thumbLoc = IntArray(2)
                thumb.getLocationInWindow(thumbLoc)
                val thumbRightInCard = (thumbLoc[0] - cardLoc[0]) + thumb.width
                if (titleLeftInCard < thumbRightInCard - dp(ctx, 16f)) {
                    hideNextEpisodeLangLabel(card)
                    wireCardLayoutListener(ctx, rv, card)
                    return
                }
                val minClearLeft = thumbRightInCard + dp(ctx, 2f)
                if (labelLeft < minClearLeft && minClearLeft + dp(ctx, 48f) < card.width) {
                    labelLeft = minClearLeft
                }
            }
            val prev = card.getTag(TAG_NEXT_EP_LANG_LABEL) as? NextEpLangDrawable
            val drawable = prev ?: NextEpLangDrawable(ctx, displayText, titleTv.typeface).also {
                card.setTag(TAG_NEXT_EP_LANG_LABEL, it)
                card.overlay.add(it)
            }
            drawable.update(displayText, titleTv.typeface)
            val labelH = drawable.intrinsicHeight
            var labelTop = titleTextBottomInCard + dp(ctx, 10f)
            val maxTop = card.height - labelH - dp(ctx, 8f)
            if (labelTop > maxTop) {
                labelTop = maxOf(titleTextBottomInCard + dp(ctx, 2f), maxTop)
            }
            val rightLimit = findRightLimitBeforeDownload(ctx, card, cardLoc, labelLeft, labelTop)
            val availableW = (rightLimit - labelLeft).coerceAtLeast(0)
            val intrinsicW = drawable.intrinsicWidth
            val labelW = if (availableW >= intrinsicW || availableW >= dp(ctx, 40f)) {
                intrinsicW.coerceAtMost(availableW)
            } else {
                intrinsicW.coerceAtMost((card.width - labelLeft - dp(ctx, 12f)).coerceAtLeast(0))
            }
            val sig = "${extractEpisodeId(model).orEmpty()}|$flags@$labelLeft,$labelTop,$labelW,$labelH"
            if (sig != card.getTag(TAG_NEXT_EP_LANG_KEY)) {
                drawable.setBounds(labelLeft, labelTop, labelLeft + labelW, labelTop + labelH)
                card.invalidate()
                card.setTag(TAG_NEXT_EP_LANG_KEY, sig)
            }
            wireCardLayoutListener(ctx, rv, card)
        }
    }

    private fun wireCardLayoutListener(ctx: Context, rv: ViewGroup, card: View) {
        if (card.getTag(TAG_NEXT_EP_LAYOUT_WIRED) == 1) return
        card.setTag(TAG_NEXT_EP_LAYOUT_WIRED, 1)
        card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (findEpisodeThumbnail(v) != null) {
                updateNextEpisodeLangLabel(ctx, rv, v)
            } else {
                hideNextEpisodeLangLabel(v)
            }
        }
    }

    private fun hideNextEpisodeLangLabel(card: View) {
        card.setTag(TAG_NEXT_EP_LANG_KEY, null)
        val existing = card.getTag(TAG_NEXT_EP_LANG_LABEL) as? NextEpLangDrawable ?: return
        runCatching { card.overlay.remove(existing) }
        card.setTag(TAG_NEXT_EP_LANG_LABEL, null)
        card.invalidate()
    }

    private fun findRightLimitBeforeDownload(
        ctx: Context,
        card: View,
        cardLoc: IntArray,
        labelLeft: Int,
        labelTop: Int,
    ): Int {
        var best = card.width - dp(ctx, 12f)
        fun scan(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is ImageView && v.width > 0 && v.width <= dp(ctx, 56f) && v.height <= dp(ctx, 56f)) {
                val loc = IntArray(2)
                v.getLocationInWindow(loc)
                val left = loc[0] - cardLoc[0]
                val bottom = (loc[1] - cardLoc[1]) + v.height
                if (left > labelLeft + dp(ctx, 64f) && bottom >= labelTop - dp(ctx, 6f)) {
                    best = minOf(best, left - dp(ctx, 8f))
                }
            } else if (v is ViewGroup) {
                for (i in 0 until v.childCount) scan(v.getChildAt(i))
            }
        }
        scan(card)
        return best
    }

    private fun findNextEpisodeTitleView(ctx: Context, root: View): TextView? {
        var best: TextView? = null
        var bestArea = 0
        fun scan(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) {
                val t = v.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) {
                    val lower = t.lowercase(Locale.ROOT)
                    if (lower == "next episode" || lower == "up next" ||
                        lower == "sub" || lower == "dub" ||
                        lower == "sub | dub" || lower == "dub | sub"
                    ) {
                        return
                    }
                    val score = v.width * v.height + if (t.length >= 6) 5000 else 0
                    if (score > bestArea && v.width >= dp(ctx, 60f)) {
                        bestArea = score
                        best = v
                    }
                }
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) scan(v.getChildAt(i))
            }
        }
        scan(root)
        return best
    }

    private fun findEpisodeThumbnail(root: View): ImageView? {
        var best: ImageView? = null
        var bestScore = 0L
        val ctx = root.context ?: return null
        val minW = dp(ctx, 80f)
        val minH = dp(ctx, 48f)
        fun scan(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is ImageView) {
                val lp = v.layoutParams
                val w = maxOf(v.width, if (lp != null && lp.width > 0) lp.width else 0)
                val h = maxOf(v.height, if (lp != null && lp.height > 0) lp.height else 0)
                if (w >= minW || h >= minH) {
                    var area = maxOf(1L, maxOf(w, minW).toLong()) * maxOf(1L, maxOf(h, minH).toLong())
                    if (w > h) area += 100000L
                    if (area > bestScore) {
                        bestScore = area
                        best = v
                    }
                }
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) scan(v.getChildAt(i))
            }
        }
        scan(root)
        return best
    }

    private fun resolveAdapterPosition(rv: ViewGroup, itemView: View): Int {
        val m = rvPosMethodCache.getOrPut(rv.javaClass) {
            findMethod(rv.javaClass, "getChildAdapterPosition", View::class.java)
                ?: findMethod(rv.javaClass, "getChildLayoutPosition", View::class.java)
                ?: return -1
        }
        return (runCatching { m.invoke(rv, itemView) }.getOrNull() as? Int) ?: -1
    }

    private fun resolveAdapterItem(rv: ViewGroup, position: Int): Any? {
        if (position < 0) return null
        val adapterMethod = rvAdapterMethodCache.getOrPut(rv.javaClass) {
            findMethod(rv.javaClass, "getAdapter") ?: return null
        }
        val adapter = runCatching { adapterMethod.invoke(rv) }.getOrNull() ?: return null
        val cls = adapter.javaClass
        val getItem = adapterGetItemCache.getOrPut(cls) {
            findMethod(cls, "c", Int::class.javaPrimitiveType!!)
                ?: findMethod(cls, "getItem", Int::class.javaPrimitiveType!!)
                ?: findMethod(cls, "a", Int::class.javaPrimitiveType!!)
        }
        if (getItem != null) {
            runCatching { return getItem.invoke(adapter, position) }
        }
        val getList = adapterListCache.getOrPut(cls) {
            (findMethod(cls, "getCurrentList") ?: findMethod(cls, "a") ?: findMethod(cls, "b"))
                ?.takeIf { List::class.java.isAssignableFrom(it.returnType) }
        }
        if (getList != null) {
            val list = runCatching { getList.invoke(adapter) as? List<*> }.getOrNull()
            if (list != null && position in list.indices) return list[position]
        }
        return null
    }

    private fun findMethod(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            runCatching {
                val m = cur!!.getDeclaredMethod(name, *params)
                m.isAccessible = true
                return m
            }
            cur = cur.superclass
        }
        return null
    }

    private fun invokeZeroArg(obj: Any, name: String): Any? {
        var cur: Class<*>? = obj.javaClass
        while (cur != null && cur != Any::class.java) {
            runCatching {
                val m = cur!!.getDeclaredMethod(name)
                m.isAccessible = true
                return m.invoke(obj)
            }
            cur = cur.superclass
        }
        return null
    }

    private class AvailState {
        var hasDub = false
        var hasSub = false
        var knownDub = false
        var knownSub = false
        fun markDub(v: Boolean) { knownDub = true; if (v) hasDub = true }
        fun markSub(v: Boolean) { knownSub = true; if (v) hasSub = true }
        fun toFlags(): Int {
            if (!knownDub && !knownSub) return AVAIL_UNKNOWN
            var f = AVAIL_NEITHER
            if (hasDub) f = f or AVAIL_DUB
            if (hasSub) f = f or AVAIL_SUB
            return f
        }
    }

    private fun extractEpisodeId(model: Any): String? {
        for (g in arrayOf("getId", "getGuid", "getEpisodeId", "getMediaId")) {
            val s = (invokeZeroArg(model, g) as? String)?.trim()
            if (!s.isNullOrEmpty()) return s
        }
        return null
    }

    private fun resolveAvailabilityCached(model: Any): Int {
        val id = extractEpisodeId(model)
        if (!id.isNullOrEmpty()) {
            synchronized(availabilityCache) {
                availabilityCache.get(id)?.let { return it }
            }
        }
        val state = AvailState()
        inspectAvailability(model, state, IdentityHashMap(), 0)
        val flags = state.toFlags()
        if (!id.isNullOrEmpty() && flags != AVAIL_UNKNOWN) {
            synchronized(availabilityCache) { availabilityCache.put(id, flags) }
        }
        return flags
    }

    private fun inspectAvailability(
        obj: Any?,
        state: AvailState,
        visited: IdentityHashMap<Any, Boolean>,
        depth: Int,
    ) {
        if (obj == null || depth > 3) return
        val clsName = obj.javaClass.name
        if (clsName.startsWith("java.") || clsName.startsWith("android.")) return
        if (visited.put(obj, true) != null) return

        if (clsName.contains("MediaLanguageModel")) {
            val txt = (invokeZeroArg(obj, "getDisplayText") as? CharSequence)?.toString().orEmpty()
            if (DUB_WORD_PATTERN.matcher(txt).find()) state.markDub(true)
            if (SUB_WORD_PATTERN.matcher(txt).find()) state.markSub(true)
            return
        }

        for (g in arrayOf("isDubbed", "getIsDubbed", "isDub", "hasDub", "hasDubbedAudio", "getHasDub", "isDubAvailable")) {
            (invokeZeroArg(obj, g) as? Boolean)?.let { state.markDub(it) }
        }
        for (g in arrayOf("isSubbed", "getIsSubbed", "isSub", "hasSub", "hasSubtitles", "getHasSub", "isSubAvailable", "hasClosedCaptions")) {
            (invokeZeroArg(obj, g) as? Boolean)?.let { state.markSub(it) }
        }
        for (g in arrayOf("getSubtitleLocales", "getAvailableSubtitleLocales", "getSubtitles", "getSubtitleTracks", "getClosedCaptionLocales", "getCcLocales")) {
            (invokeZeroArg(obj, g) as? Collection<*>)?.let { state.markSub(it.isNotEmpty()) }
        }
        for (g in arrayOf("getAudioLocales", "getAvailableAudioLocales", "getAudioTracks", "getDubLocales", "getVersions")) {
            val col = invokeZeroArg(obj, g) as? Collection<*> ?: continue
            if (col.size > 1) state.markDub(true)
        }
        invokeZeroArg(obj, "getMediaLanguageModel")?.let { inspectAvailability(it, state, visited, depth + 1) }

        // Named field fallback for R8-obfuscated getters
        val fields = modelFieldsCache.getOrPut(obj.javaClass) {
            buildList {
                var c: Class<*>? = obj.javaClass
                while (c != null && c != Any::class.java) {
                    c.declaredFields.forEach { f ->
                        f.isAccessible = true
                        add(f)
                    }
                    c = c.superclass
                }
            }
        }
        for (f in fields) {
            val fname = f.name.lowercase(Locale.ROOT)
            val v = runCatching { f.get(obj) }.getOrNull() ?: continue
            when {
                fname.contains("dub") && v is Boolean -> state.markDub(v)
                fname.contains("sub") && v is Boolean -> state.markSub(v)
                (fname.contains("audio") || fname.contains("version")) && v is Collection<*> && v.size > 1 -> state.markDub(true)
                fname.contains("subtitle") && v is Collection<*> -> state.markSub(v.isNotEmpty())
                v is CharSequence && fname.contains("lang") -> {
                    val s = v.toString()
                    if (DUB_WORD_PATTERN.matcher(s).find()) state.markDub(true)
                    if (SUB_WORD_PATTERN.matcher(s).find()) state.markSub(true)
                }
            }
        }

        if (depth < 3) {
            for (g in arrayOf("getAsset", "getPlayableAsset", "getEpisode", "getEpisodeMetadata", "getMetadata", "getMedia", "getPanel", "getLabelUiModel")) {
                invokeZeroArg(obj, g)?.let { inspectAvailability(it, state, visited, depth + 1) }
            }
            for (f in fields) {
                val child = runCatching { f.get(obj) }.getOrNull() ?: continue
                val cn = child.javaClass.name
                if (!cn.startsWith("java.") && !cn.startsWith("android.") &&
                    (cn.contains("crunchyroll", ignoreCase = true) || cn.contains("ellation", ignoreCase = true))
                ) {
                    inspectAvailability(child, state, visited, depth + 1)
                }
            }
        }
    }

    private fun formatAvailabilityBody(flags: Int): String? {
        val dub = (flags and AVAIL_DUB) != 0
        val sub = (flags and AVAIL_SUB) != 0
        return when {
            dub && sub -> "Dub | Sub"
            dub -> "Dub"
            sub -> "Sub"
            else -> null
        }
    }

    private class DubSubBadgeDrawable(ctx: Context, var flags: Int) : Drawable() {
        private val d = ctx.resources.displayMetrics.density
        private val hPadPx = 5.5f * d
        private val gapPx = 4.5f * d
        private val hpWidthPx = 10.5f * d
        private val ccWidthPx = 12.2f * d
        private val heightPx = 17.5f * d
        private val cornerPx = 5.5f * d
        private val containerRect = RectF()
        private val tmpRect = RectF()

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (0.75f * d).coerceAtLeast(1f)
            color = 0x3DFFFFFF
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xF5FFFFFF.toInt()
        }
        private val hpFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xF5FFFFFF.toInt()
        }

        override fun getIntrinsicWidth(): Int {
            val dub = (flags and AVAIL_DUB) != 0
            val sub = (flags and AVAIL_SUB) != 0
            val contentW = when {
                dub && sub -> hpWidthPx + gapPx + ccWidthPx
                dub -> hpWidthPx
                sub -> ccWidthPx
                else -> 0f
            }
            return if (contentW > 0f) Math.round(hPadPx * 2f + contentW) else 0
        }

        override fun getIntrinsicHeight(): Int = Math.round(heightPx)

        override fun onBoundsChange(b: Rect) {
            super.onBoundsChange(b)
            val inset = maxOf(0.5f, 0.4f * d)
            containerRect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
            if (containerRect.height() > 0f) {
                fillPaint.shader = LinearGradient(
                    0f, containerRect.top, 0f, containerRect.bottom,
                    intArrayOf(0xD1171A21.toInt(), 0xCC090A0D.toInt()),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        }

        override fun draw(canvas: Canvas) {
            if (flags <= AVAIL_NEITHER) return
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            canvas.drawRoundRect(containerRect, cornerPx, cornerPx, fillPaint)
            canvas.drawRoundRect(containerRect, cornerPx, cornerPx, rimPaint)
            val dub = (flags and AVAIL_DUB) != 0
            val sub = (flags and AVAIL_SUB) != 0
            val cy = (b.top + b.bottom) * 0.5f
            var x = b.left + hPadPx
            if (dub) {
                val cx = x + hpWidthPx * 0.5f
                val arcR = hpWidthPx * 0.40f
                val arcCy = cy + 0.1f * d
                iconPaint.strokeWidth = maxOf(1.1f, 1.25f * d)
                tmpRect.set(cx - arcR, arcCy - arcR - 0.5f * d, cx + arcR, arcCy + arcR - 0.5f * d)
                canvas.drawArc(tmpRect, 180f, 180f, false, iconPaint)
                canvas.drawLine(cx - arcR, arcCy - 0.5f * d, cx - arcR, arcCy + 1.4f * d, iconPaint)
                canvas.drawLine(cx + arcR, arcCy - 0.5f * d, cx + arcR, arcCy + 1.4f * d, iconPaint)
                val cupW = 2.6f * d
                val cupH = 4.6f * d
                val cupR = 1.15f * d
                val cupTop = cy - 0.1f * d
                tmpRect.set(cx - arcR - cupW * 0.32f, cupTop, cx - arcR + cupW * 0.68f, cupTop + cupH)
                canvas.drawRoundRect(tmpRect, cupR, cupR, hpFillPaint)
                tmpRect.set(cx + arcR - cupW * 0.68f, cupTop, cx + arcR + cupW * 0.32f, cupTop + cupH)
                canvas.drawRoundRect(tmpRect, cupR, cupR, hpFillPaint)
                x += hpWidthPx + gapPx
            }
            if (sub) {
                val boxH = 9.8f * d
                iconPaint.strokeWidth = maxOf(1.0f, 1.05f * d)
                tmpRect.set(x + 0.5f * d, cy - boxH * 0.5f + 0.3f * d, x + ccWidthPx - 0.5f * d, cy + boxH * 0.5f - 0.3f * d)
                canvas.drawRoundRect(tmpRect, 2.0f * d, 2.0f * d, iconPaint)
                val cW = 3.2f * d
                val cH = 4.4f * d
                val cGap = 1.3f * d
                val c1Left = x + (ccWidthPx - (cW * 2f + cGap)) * 0.5f + 0.25f * d
                val c2Left = c1Left + cW + cGap
                iconPaint.strokeWidth = maxOf(0.95f, 1.05f * d)
                tmpRect.set(c1Left, cy - cH * 0.5f, c1Left + cW, cy + cH * 0.5f)
                canvas.drawArc(tmpRect, 45f, 270f, false, iconPaint)
                tmpRect.set(c2Left, cy - cH * 0.5f, c2Left + cW, cy + cH * 0.5f)
                canvas.drawArc(tmpRect, 45f, 270f, false, iconPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            rimPaint.alpha = alpha
            iconPaint.alpha = alpha
            hpFillPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            rimPaint.colorFilter = colorFilter
            iconPaint.colorFilter = colorFilter
            hpFillPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class NextEpLangDrawable(ctx: Context, text: String, baseTypeface: Typeface?) : Drawable() {
        private val d = ctx.resources.displayMetrics.density
        private val diamondHalf = 2.6f * d
        private val gap = 5.5f * d
        private val diamondPath = Path()
        private val diamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xE0FFFFFF.toInt()
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = 0xEBFFFFFF.toInt()
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, ctx.resources.displayMetrics)
            letterSpacing = 0.01f
        }
        private var labelText = ""

        init {
            update(text, baseTypeface)
        }

        fun update(newText: String, baseTypeface: Typeface?) {
            labelText = newText
            textPaint.typeface = if (baseTypeface != null) Typeface.create(baseTypeface, Typeface.NORMAL) else Typeface.DEFAULT
        }

        override fun getIntrinsicWidth(): Int =
            Math.ceil((diamondHalf * 2f + gap + textPaint.measureText(labelText)).toDouble()).toInt()

        override fun getIntrinsicHeight(): Int {
            val fm = textPaint.fontMetrics
            return Math.ceil((fm.descent - fm.ascent + 2f * d).toDouble()).toInt()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val cy = (b.top + b.bottom) * 0.5f
            val cx = b.left + diamondHalf
            diamondPath.reset()
            diamondPath.moveTo(cx, cy - diamondHalf)
            diamondPath.lineTo(cx + diamondHalf, cy)
            diamondPath.lineTo(cx, cy + diamondHalf)
            diamondPath.lineTo(cx - diamondHalf, cy)
            diamondPath.close()
            canvas.drawPath(diamondPath, diamondPaint)
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(labelText, b.left + diamondHalf * 2f + gap, baseline, textPaint)
        }

        override fun setAlpha(alpha: Int) {
            diamondPaint.alpha = alpha
            textPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            diamondPaint.colorFilter = colorFilter
            textPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
