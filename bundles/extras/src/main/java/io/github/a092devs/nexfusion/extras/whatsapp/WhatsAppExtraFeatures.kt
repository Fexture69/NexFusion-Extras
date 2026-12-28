// Ported from cq61tech/WhatsPosed (GPL-3.0), a fork of Dev4Mod/WaEnhancer.
// https://github.com/cq61tech/WhatsPosed
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.whatsapp

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.Ringtone
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.text.InputFilter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.a092devs.nexfusion.PatchExecutor
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.extras.common.DialogLayoutHelper
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Additional WhatsApp enhancements:
 * - Strip image/document EXIF metadata on send
 * - Remove media caption length limit
 * - Chat statistics dialog
 */
internal object WhatsAppExtraFeatures {
    @Volatile var stripDocumentExif = false
    @Volatile var removeCaptionLimit = false
    @Volatile var chatStats = false
    @Volatile var reactionHistory = false
    @Volatile var unsupportedAudioTranscode = false
    @Volatile var volumeCallMute = false

    private val captionHooked = AtomicBoolean(false)
    private val exifHooked = AtomicBoolean(false)
    private val volumeCallMuteHooked = AtomicBoolean(false)
    private val reactionHistoryHooked = AtomicBoolean(false)
    private val audioTranscodeHooked = AtomicBoolean(false)
    private val lockedChatsGuardHooked = AtomicBoolean(false)
    @Volatile private var activeRingtoneRef: java.lang.ref.WeakReference<Ringtone>? = null
    @Volatile private var activeMediaPlayerRef: java.lang.ref.WeakReference<MediaPlayer>? = null
    private val inReactionHook = ThreadLocal.withInitial { false }
    private val suppressLockedNotifs = ThreadLocal.withInitial { false }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dbExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NexFusion-WA-Extra").apply { isDaemon = true }
    }

    private const val MAX_IMAGE_BYTES = 35 * 1024 * 1024
    private const val TOAST_DEBOUNCE_MS = 3000L
    private val PNG_SIG = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val PNG_DROP_CHUNKS = setOf("eXIf", "tEXt", "zTXt", "iTXt", "tIME")
    private val lastToastMs = AtomicLong(0L)
    private val lastPickerWindowMs = AtomicLong(0L)
    private val inExifHook = ThreadLocal.withInitial { false }

    fun syncFromPrefs(context: Context) {
        stripDocumentExif = WhatsAppPrefs.getBool(context, "strip_document_exif", false)
        removeCaptionLimit = WhatsAppPrefs.getBool(context, "remove_caption_limit", false)
        chatStats = WhatsAppPrefs.getBool(context, "chat_stats", false)
        reactionHistory = WhatsAppPrefs.getBool(context, "reaction_history", false)
        unsupportedAudioTranscode = WhatsAppPrefs.getBool(context, "unsupported_audio_transcode", false)
        volumeCallMute = WhatsAppPrefs.getBool(context, "volume_call_mute", false)
    }

    fun ensureHooked(patchExecutor: PatchExecutor, appContext: Context) {
        syncFromPrefs(appContext)
        ensureCaptionLimitHooked()
        ensureExifStripperHooked(appContext)
        ensureVolumeCallMuteHooked(appContext)
        ensureReactionHistoryHooked(appContext)
        ensureUnsupportedAudioTranscodeHooked(patchExecutor, appContext)
        ensureLockedChatsNotificationGuard(patchExecutor, appContext)
    }

    private fun ensureVolumeCallMuteHooked(appContext: Context) {
        if (!volumeCallMuteHooked.compareAndSet(false, true)) return
        runCatching {
            fun silenceActiveRingtone() {
                runCatching { activeRingtoneRef?.get()?.stop() }
                runCatching {
                    activeMediaPlayerRef?.get()?.let { mp ->
                        if (mp.isPlaying) {
                            mp.setVolume(0f, 0f)
                            mp.pause()
                        }
                    }
                }
                @Suppress("DEPRECATION")
                runCatching {
                    (appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.cancel()
                }
            }

            XposedBridge.hookAllMethods(
                Ringtone::class.java,
                "play",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val rt = param.thisObject as? Ringtone ?: return
                        activeRingtoneRef = java.lang.ref.WeakReference(rt)
                    }
                },
            )
            XposedBridge.hookAllMethods(
                MediaPlayer::class.java,
                "start",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val mp = param.thisObject as? MediaPlayer ?: return
                        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        if (am?.mode == AudioManager.MODE_RINGTONE) {
                            activeMediaPlayerRef = java.lang.ref.WeakReference(mp)
                        }
                    }
                },
            )
            XposedBridge.hookAllMethods(
                Activity::class.java,
                "dispatchKeyEvent",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!volumeCallMute) return
                        val event = param.args.getOrNull(0) as? KeyEvent ?: return
                        if (event.action != KeyEvent.ACTION_DOWN) return
                        val code = event.keyCode
                        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) return
                        val rt = activeRingtoneRef?.get()
                        val mp = activeMediaPlayerRef?.get()
                        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        val isRinging = (rt != null && runCatching { rt.isPlaying }.getOrDefault(false)) ||
                            (mp != null && runCatching { mp.isPlaying }.getOrDefault(false)) ||
                            am?.mode == AudioManager.MODE_RINGTONE
                        if (!isRinging) return
                        silenceActiveRingtone()
                        param.result = true
                    }
                },
            )
        }
    }

    private fun ensureCaptionLimitHooked() {
        if (!captionHooked.compareAndSet(false, true)) return
        runCatching {
            XposedBridge.hookAllMethods(
                TextView::class.java,
                "setFilters",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!removeCaptionLimit) return
                        val editText = param.thisObject as? EditText ?: return
                        val rawFilters = param.args.getOrNull(0) as? Array<*> ?: return
                        if (rawFilters.isEmpty() || !isCaptionInput(editText)) return
                        val inputFilters = rawFilters.filterIsInstance<InputFilter>()
                        if (inputFilters.isEmpty()) return
                        val kept = inputFilters.filterNot { isCaptionLengthFilter(it) }
                        if (kept.size != inputFilters.size) {
                            param.args[0] = kept.toTypedArray()
                            hideCounterView(editText)
                        }
                    }
                },
            )
        }
    }

    private fun isCaptionInput(editText: EditText): Boolean {
        val resName = runCatching {
            if (editText.id != View.NO_ID) editText.resources.getResourceEntryName(editText.id) else ""
        }.getOrDefault("")
        if (resName.contains("caption", ignoreCase = true)) return true
        var ctx = editText.context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) {
                val n = ctx.javaClass.name
                return n.contains("MediaComposer", ignoreCase = true) ||
                    n.contains("StatusComposer", ignoreCase = true) ||
                    n.contains("DocumentPreview", ignoreCase = true) ||
                    n.contains("Caption", ignoreCase = true)
            }
            ctx = ctx.baseContext
        }
        return false
    }

    private fun isCaptionLengthFilter(filter: InputFilter): Boolean {
        if (filter is InputFilter.LengthFilter) {
            val max = runCatching { filter.max }.getOrDefault(-1)
            return max in 700..1024
        }
        if (filter.javaClass.name.startsWith("android.")) return false
        var clazz: Class<*>? = filter.javaClass
        while (clazz != null && clazz != Any::class.java) {
            for (field in clazz.declaredFields) {
                if (field.type == Int::class.javaPrimitiveType || field.type == Int::class.javaObjectType) {
                    val value = runCatching {
                        field.isAccessible = true
                        (field.get(filter) as? Number)?.toInt()
                    }.getOrNull()
                    if (value == 1024 || value == 700) return true
                }
            }
            clazz = clazz.superclass
        }
        return false
    }

    private fun hideCounterView(editText: EditText) {
        editText.post {
            runCatching {
                val counterId = editText.resources.getIdentifier("counter", "id", editText.context.packageName)
                if (counterId > 0) {
                    (editText.rootView?.findViewById<View>(counterId))?.visibility = View.GONE
                }
            }
        }
    }

    private fun ensureExifStripperHooked(appContext: Context) {
        if (!exifHooked.compareAndSet(false, true)) return
        runCatching {
            XposedBridge.hookAllMethods(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!stripDocumentExif) return
                        val act = param.thisObject as? Activity ?: return
                        val cls = act.javaClass.name.lowercase(Locale.ROOT)
                        if (cls.contains("document") || cls.contains("picker") || cls.contains("share") || cls.contains("composer")) {
                            lastPickerWindowMs.set(SystemClock.elapsedRealtime())
                        }
                    }
                },
            )
            val method = ContentResolver::class.java.getDeclaredMethod("openInputStream", Uri::class.java)
            XposedBridge.hookMethod(
                method,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!stripDocumentExif || inExifHook.get() == true) return
                        val uri = param.args.getOrNull(0) as? Uri ?: return
                        val stream = param.result as? InputStream ?: return
                        if (!isEligibleUri(uri)) return
                        inExifHook.set(true)
                        try {
                            val buffered = if (stream.markSupported()) stream else BufferedInputStream(stream, 16384)
                            buffered.mark(16)
                            val header = ByteArray(12)
                            val read = readFullyUpTo(buffered, header)
                            buffered.reset()
                            if (read < 12 || !isSupportedImageHeader(header)) {
                                param.result = buffered
                                return
                            }
                            val (data, exceeded) = readUpToLimit(buffered, MAX_IMAGE_BYTES)
                            if (exceeded) {
                                param.result = SequenceInputStream(ByteArrayInputStream(data), buffered)
                                return
                            }
                            runCatching { buffered.close() }
                            val cleaned = stripImageMetadata(data)
                            if (cleaned != null) {
                                param.result = ByteArrayInputStream(cleaned)
                                notifyStripped(appContext)
                            } else {
                                param.result = ByteArrayInputStream(data)
                            }
                        } catch (_: Throwable) {
                        } finally {
                            inExifHook.set(false)
                        }
                    }
                },
            )
        }
    }

    private fun isEligibleUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "content" && scheme != "file") return false
        val s = uri.toString().lowercase(Locale.ROOT)
        if (s.contains("com.whatsapp") && !s.contains("cache") && !s.contains("shared")) {
            return SystemClock.elapsedRealtime() - lastPickerWindowMs.get() < 15_000L
        }
        return true
    }

    private fun readFullyUpTo(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun readUpToLimit(input: InputStream, limit: Int): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray() to false
            total += n
            out.write(buf, 0, n)
            if (total > limit) return out.toByteArray() to true
        }
    }

    private fun isSupportedImageHeader(h: ByteArray): Boolean {
        val isJpeg = h.size >= 3 && h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte()
        val isPng = h.size >= 8 && h.sliceArray(0 until 8).contentEquals(PNG_SIG)
        return isJpeg || isPng
    }

    private fun stripImageMetadata(data: ByteArray): ByteArray? {
        if (data.size >= 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() && data[2] == 0xFF.toByte()) {
            return stripJpegMetadata(data)
        }
        if (data.size >= 8 && data.sliceArray(0 until 8).contentEquals(PNG_SIG)) {
            return stripPngMetadata(data)
        }
        return null
    }

    private fun stripJpegMetadata(data: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(data.size)
        out.write(0xFF)
        out.write(0xD8)
        var i = 2
        var stripped = false
        while (i + 1 < data.size) {
            if (data[i] != 0xFF.toByte()) break
            while (i < data.size && data[i] == 0xFF.toByte()) i++
            if (i >= data.size) break
            val marker = data[i].toInt() and 0xFF
            i++
            if (marker == 0xD9) {
                out.write(0xFF); out.write(0xD9)
                break
            }
            if (marker == 0xDA) {
                out.write(0xFF); out.write(0xDA)
                out.write(data, i, data.size - i)
                break
            }
            if (marker == 0x00 || (marker in 0xD0..0xD7) || marker == 0x01) {
                out.write(0xFF); out.write(marker)
                continue
            }
            if (i + 1 >= data.size) break
            val len = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            if (len < 2 || i + len > data.size) break
            val drop = (marker in 0xE1..0xEF) || marker == 0xFE
            if (drop) {
                stripped = true
            } else {
                out.write(0xFF); out.write(marker)
                out.write(data, i, len)
            }
            i += len
        }
        return if (stripped) out.toByteArray() else null
    }

    private fun stripPngMetadata(data: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(data.size)
        out.write(PNG_SIG)
        var i = 8
        var stripped = false
        while (i + 12 <= data.size) {
            val len = ((data[i].toInt() and 0xFF) shl 24) or
                ((data[i + 1].toInt() and 0xFF) shl 16) or
                ((data[i + 2].toInt() and 0xFF) shl 8) or
                (data[i + 3].toInt() and 0xFF)
            if (len < 0 || i + 12L + len > data.size) break
            val type = String(data, i + 4, 4, Charsets.US_ASCII)
            val totalChunk = 12 + len
            if (type in PNG_DROP_CHUNKS) {
                stripped = true
            } else {
                out.write(data, i, totalChunk)
            }
            i += totalChunk
            if (type == "IEND") break
        }
        return if (stripped) out.toByteArray() else null
    }

    private fun notifyStripped(context: Context) {
        val now = SystemClock.elapsedRealtime()
        val prev = lastToastMs.get()
        if (now - prev >= TOAST_DEBOUNCE_MS && lastToastMs.compareAndSet(prev, now)) {
            mainHandler.post {
                Toast.makeText(context, "Image EXIF metadata stripped", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun showChatStatsForConversation(activity: Activity) {
        val rawJid = activity.intent?.getStringExtra("jid")
            ?: activity.intent?.extras?.getString("jid")
            ?: activity.intent?.getStringExtra("phone_jid")
        val phoneJid = activity.intent?.getStringExtra("phone_jid")
        if (rawJid.isNullOrBlank()) {
            Toast.makeText(activity, "Unable to identify chat JID", Toast.LENGTH_SHORT).show()
            return
        }
        val title = activity.title?.toString()?.takeIf { it.isNotBlank() }
            ?: rawJid.substringBefore("@")
        dbExecutor.execute {
            val stats = queryStatsFromDb(activity, rawJid, phoneJid)
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (stats == null || stats.total == 0L) {
                    Toast.makeText(activity, "No message statistics available", Toast.LENGTH_SHORT).show()
                } else {
                    showStatsDialog(activity, title, stats)
                }
            }
        }
    }

    private data class ChatStatsData(
        val total: Long,
        val sent: Long,
        val received: Long,
        val textCount: Long,
        val imageCount: Long,
        val videoCount: Long,
        val audioCount: Long,
        val stickerCount: Long,
        val docCount: Long,
        val firstTs: Long,
        val lastTs: Long,
    )

    private fun queryStatsFromDb(context: Context, rawJid: String, phoneJid: String? = null): ChatStatsData? {
        val dbFile = File(context.applicationInfo.dataDir, "databases/msgstore.db")
        if (!dbFile.exists()) return null
        return runCatching {
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val candidates = linkedSetOf(rawJid).apply {
                    if (!phoneJid.isNullOrBlank()) add(phoneJid)
                }
                val chatRowIds = linkedSetOf<Long>()
                val hasJidMap = db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='jid_map'",
                    null,
                ).use { it.moveToFirst() }

                for (cand in candidates) {
                    val userPart = cand.substringBefore("@")
                    db.rawQuery(
                        "SELECT c._id FROM chat c JOIN jid j ON c.jid_row_id = j._id WHERE j.raw_string = ? OR j.user = ?",
                        arrayOf(cand, userPart),
                    ).use { c ->
                        while (c.moveToNext()) chatRowIds.add(c.getLong(0))
                    }
                    if (hasJidMap) {
                        db.rawQuery(
                            """
                            SELECT c._id FROM chat c
                            WHERE c.jid_row_id IN (
                                SELECT m.lid_row_id FROM jid_map m JOIN jid j ON m.jid_row_id = j._id WHERE j.raw_string = ? OR j.user = ?
                                UNION
                                SELECT m.jid_row_id FROM jid_map m JOIN jid j ON m.lid_row_id = j._id WHERE j.raw_string = ? OR j.user = ?
                            )
                            """.trimIndent(),
                            arrayOf(cand, userPart, cand, userPart),
                        ).use { c ->
                            while (c.moveToNext()) chatRowIds.add(c.getLong(0))
                        }
                    }
                }
                if (chatRowIds.isEmpty()) return@use null
                val placeholders = chatRowIds.joinToString(",") { "?" }
                val args = chatRowIds.map { it.toString() }.toTypedArray()
                db.rawQuery(
                    """
                    SELECT
                        COUNT(*),
                        SUM(CASE WHEN from_me = 1 THEN 1 ELSE 0 END),
                        SUM(CASE WHEN from_me = 0 THEN 1 ELSE 0 END),
                        SUM(CASE WHEN message_type = 0 THEN 1 ELSE 0 END),
                        SUM(CASE WHEN message_type = 1 THEN 1 ELSE 0 END),
                        SUM(CASE WHEN message_type = 3 THEN 1 ELSE 0 END),
                        SUM(CASE WHEN message_type IN (2, 82) THEN 1 ELSE 0 END),
                        SUM(CASE WHEN message_type = 20 THEN 1 ELSE 0 END),
                        SUM(CASE WHEN message_type = 9 THEN 1 ELSE 0 END),
                        MIN(timestamp),
                        MAX(timestamp)
                    FROM message
                    WHERE chat_row_id IN ($placeholders) AND message_type != 7
                    """.trimIndent(),
                    args,
                ).use { c ->
                    if (!c.moveToFirst()) return@use null
                    ChatStatsData(
                        total = c.getLong(0),
                        sent = c.getLong(1),
                        received = c.getLong(2),
                        textCount = c.getLong(3),
                        imageCount = c.getLong(4),
                        videoCount = c.getLong(5),
                        audioCount = c.getLong(6),
                        stickerCount = c.getLong(7),
                        docCount = c.getLong(8),
                        firstTs = c.getLong(9),
                        lastTs = c.getLong(10),
                    )
                }
            }
        }.getOrNull()
    }

    private fun showStatsDialog(activity: Activity, chatTitle: String, stats: ChatStatsData) {
        val nf = NumberFormat.getIntegerInstance()
        val df = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
        val palette = WhatsAppThemeState.resolveDialogPalette(activity)
        fun dp(v: Float) = (v * activity.resources.displayMetrics.density).toInt()

        val root = DialogLayoutHelper.createMaxHeightLinearLayout(activity, 0.80f).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.bgColor)
                cornerRadius = dp(22f).toFloat()
            }
            clipToOutline = true
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(16f), dp(20f), dp(12f))
            setBackgroundColor(palette.headerBg)
        }
        header.addView(TextView(activity).apply {
            text = "Chat Statistics"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        header.addView(TextView(activity).apply {
            text = chatTitle
            textSize = 12.5f
            setTextColor(palette.textSecondary)
        })
        root.addView(header)

        val scroll = ScrollView(activity)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        val rows = listOf(
            "Total messages" to nf.format(stats.total),
            "Sent / Received" to "${nf.format(stats.sent)} / ${nf.format(stats.received)}",
            "Text messages" to nf.format(stats.textCount),
            "Photos" to nf.format(stats.imageCount),
            "Videos" to nf.format(stats.videoCount),
            "Voice / Audio" to nf.format(stats.audioCount),
            "Stickers" to nf.format(stats.stickerCount),
            "Documents" to nf.format(stats.docCount),
            "First message" to if (stats.firstTs > 0) df.format(Date(stats.firstTs)) else "—",
            "Latest message" to if (stats.lastTs > 0) df.format(Date(stats.lastTs)) else "—",
        )
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardColor)
                cornerRadius = dp(14f).toFloat()
            }
            setPadding(dp(16f), dp(6f), dp(16f), dp(6f))
        }
        rows.forEachIndexed { idx, (label, value) ->
            if (idx > 0) {
                card.addView(View(activity).apply {
                    setBackgroundColor(palette.dividerColor)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                })
            }
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10f), 0, dp(10f))
            }
            row.addView(TextView(activity).apply {
                text = label
                textSize = 14f
                setTextColor(palette.textSecondary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(activity).apply {
                text = value
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(palette.textPrimary)
            })
            card.addView(row)
        }
        body.addView(card)
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        lateinit var dlg: AlertDialog
        val btnBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(16f), dp(8f), dp(16f), dp(14f))
        }
        btnBar.addView(TextView(activity).apply {
            text = "Close"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(20f), dp(9f), dp(20f), dp(9f))
            background = GradientDrawable().apply {
                setColor(palette.accent)
                cornerRadius = dp(20f).toFloat()
            }
            setOnClickListener { dlg.dismiss() }
        })
        root.addView(btnBar)

        dlg = AlertDialog.Builder(activity).setView(root).create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.show()
        DialogLayoutHelper.applyResponsiveWindowWidth(dlg.window, activity)
    }

    private fun ensureReactionHistoryHooked(appContext: Context) {
        if (!reactionHistoryHooked.compareAndSet(false, true)) return
        runCatching {
            val insertMethod = SQLiteDatabase::class.java.getDeclaredMethod(
                "insertWithOnConflict",
                String::class.java,
                String::class.java,
                ContentValues::class.java,
                Int::class.javaPrimitiveType,
            )
            val updateMethod = SQLiteDatabase::class.java.getDeclaredMethod(
                "updateWithOnConflict",
                String::class.java,
                ContentValues::class.java,
                String::class.java,
                Array<String>::class.java,
                Int::class.javaPrimitiveType,
            )
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!reactionHistory || inReactionHook.get() == true) return
                    val db = param.thisObject as? SQLiteDatabase ?: return
                    val table = param.args.getOrNull(0) as? String ?: return
                    if (table != "message_add_on_reaction" || !db.path.endsWith("msgstore.db")) return
                    val values = param.args.firstOrNull { it is ContentValues } as? ContentValues ?: return
                    inReactionHook.set(true)
                    try {
                        val emoji = values.getAsString("reaction") ?: ""
                        val addOnId = values.getAsLong("message_add_on_row_id") ?: return
                        recordReactionFromDb(appContext, db, addOnId, emoji)
                    } catch (_: Throwable) {
                    } finally {
                        inReactionHook.set(false)
                    }
                }
            }
            XposedBridge.hookMethod(insertMethod, hook)
            XposedBridge.hookMethod(updateMethod, hook)
        }
    }

    private fun recordReactionFromDb(context: Context, db: SQLiteDatabase, addOnRowId: Long, emoji: String) {
        var keyId: String? = null
        var sender = "Contact"
        var fromMe = 0
        var ts = System.currentTimeMillis()
        db.rawQuery(
            """
            SELECT m.key_id, mao.from_me, mao.timestamp, j.raw_string
            FROM message_add_on mao
            JOIN message m ON mao.parent_message_row_id = m._id
            LEFT JOIN jid j ON mao.sender_jid_row_id = j._id
            WHERE mao._id = ?
            """.trimIndent(),
            arrayOf(addOnRowId.toString()),
        ).use { c ->
            if (c.moveToFirst()) {
                keyId = c.getString(0)
                fromMe = c.getInt(1)
                ts = c.getLong(2).takeIf { it > 0 } ?: ts
                val raw = c.getString(3)
                sender = if (fromMe == 1) "You" else raw?.substringBefore("@") ?: "Contact"
            }
        }
        val k = keyId ?: return
        val actionText = if (emoji.isBlank()) "Removed reaction" else "Reacted $emoji"
        val sp = context.getSharedPreferences("nf_wa_reaction_history", Context.MODE_PRIVATE)
        val existing = sp.getString(k, "").orEmpty()
        val entry = "$ts|$sender|$actionText"
        val updated = if (existing.isBlank()) entry else "$existing\n$entry"
        sp.edit().putString(k, updated.lines().takeLast(25).joinToString("\n")).apply()
    }

    fun showReactionHistoryDialog(activity: Activity, msgKey: String) {
        val sp = activity.getSharedPreferences("nf_wa_reaction_history", Context.MODE_PRIVATE)
        val lines = sp.getString(msgKey, "").orEmpty().lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            Toast.makeText(activity, "No reaction history recorded for this message", Toast.LENGTH_SHORT).show()
            return
        }
        val df = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        val palette = WhatsAppThemeState.resolveDialogPalette(activity)
        fun dp(v: Float) = (v * activity.resources.displayMetrics.density).toInt()
        val root = DialogLayoutHelper.createMaxHeightLinearLayout(activity, 0.78f).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.bgColor)
                cornerRadius = dp(22f).toFloat()
            }
            clipToOutline = true
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(16f), dp(20f), dp(12f))
            setBackgroundColor(palette.headerBg)
        }
        header.addView(TextView(activity).apply {
            text = "Reaction History"
            textSize = DialogLayoutHelper.resolveThemeTextSizeSp(activity, android.R.attr.textAppearanceMedium, 17f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        })
        root.addView(header)

        val scroll = ScrollView(activity)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardColor)
                cornerRadius = dp(14f).toFloat()
            }
            setPadding(dp(16f), dp(6f), dp(16f), dp(6f))
        }
        lines.reversed().forEachIndexed { idx, raw ->
            val parts = raw.split("|", limit = 3)
            if (parts.size == 3) {
                if (idx > 0) {
                    card.addView(View(activity).apply {
                        setBackgroundColor(palette.dividerColor)
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    })
                }
                val ts = parts[0].toLongOrNull() ?: 0L
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(10f), 0, dp(10f))
                }
                row.addView(TextView(activity).apply {
                    text = "${parts[1]} · ${parts[2]}"
                    textSize = DialogLayoutHelper.resolveThemeTextSizeSp(activity, android.R.attr.textAppearanceListItem, 14.5f)
                    setTextColor(palette.textPrimary)
                })
                if (ts > 0) {
                    row.addView(TextView(activity).apply {
                        text = df.format(Date(ts))
                        textSize = DialogLayoutHelper.resolveThemeTextSizeSp(activity, android.R.attr.textAppearanceSmall, 12f)
                        setTextColor(palette.textSecondary)
                    })
                }
                card.addView(row)
            }
        }
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        wrap.addView(card)
        scroll.addView(wrap)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        lateinit var dlg: AlertDialog
        val btnBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(16f), dp(8f), dp(16f), dp(14f))
        }
        btnBar.addView(DialogLayoutHelper.createBackPillButton(activity, palette) { dlg.dismiss() })
        root.addView(btnBar)
        dlg = AlertDialog.Builder(activity).setView(root).create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.show()
        DialogLayoutHelper.applyResponsiveWindowWidth(dlg.window, activity)
    }

    private fun ensureUnsupportedAudioTranscodeHooked(patchExecutor: PatchExecutor, appContext: Context) {
        if (!audioTranscodeHooked.compareAndSet(false, true)) return
        runCatching {
            val uploadCls = patchExecutor.dexkit.getClassDirectOrNull("wa_video_upload_params") {
                findClass {
                    matcher {
                        usingStrings("shouldTranscodeAudio")
                    }
                }.firstOrNull()
            }?.getInstance(appContext.classLoader) ?: return
            val boolFields = uploadCls.declaredFields.filter { it.type == Boolean::class.javaPrimitiveType }
            val fileField = uploadCls.declaredFields.firstOrNull { it.type == File::class.java } ?: return
            boolFields.forEach { it.isAccessible = true }
            fileField.isAccessible = true
            XposedBridge.hookAllConstructors(
                uploadCls,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!unsupportedAudioTranscode) return
                        val inst = param.thisObject ?: return
                        val input = runCatching { fileField.get(inst) as? File }.getOrNull() ?: return
                        if (!input.exists() || input.length() == 0L) return
                        if (hasUnsupportedAacObjectType(input)) {
                            boolFields.firstOrNull()?.let { f ->
                                runCatching { f.setBoolean(inst, true) }
                            }
                        }
                    }
                },
            )
        }
    }

    private fun hasUnsupportedAacObjectType(file: File): Boolean {
        val supported = setOf(1, 2, 5, 29)
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                if (mime != "audio/mp4a-latm") return false
                val csd = format.getByteBuffer("csd-0")?.duplicate()
                val objType = if (csd != null && csd.remaining() >= 1) {
                    val b0 = csd.get().toInt() and 0xFF
                    val t = b0 ushr 3
                    if (t != 31) t else if (csd.remaining() >= 1) 32 + (((b0 and 0x07) shl 3) or ((csd.get().toInt() and 0xFF) ushr 5)) else null
                } else if (format.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
                    runCatching { format.getInteger(MediaFormat.KEY_AAC_PROFILE) }.getOrNull()
                } else null
                return objType != null && objType !in supported
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            extractor.release()
        }
    }

    private fun ensureLockedChatsNotificationGuard(patchExecutor: PatchExecutor, appContext: Context) {
        if (!lockedChatsGuardHooked.compareAndSet(false, true)) return
        runCatching {
            val notifMethod = patchExecutor.dexkit.getMethodDirectOrNull("wa_locked_notif_method") {
                findMethod {
                    matcher {
                        usingStrings("LastMessageStore/getLastMessagesForNotificationAfterReply")
                    }
                }.singleOrNull()
            }?.getMethodInstance(appContext.classLoader) ?: return
            val lockedGetter = patchExecutor.dexkit.getMethodDirectOrNull("wa_locked_chats_getter") {
                val lockedFrag = findClass {
                    matcher { className("com.whatsapp.conversation.conversationslist.LockedConversationsFragment") }
                }.firstOrNull()
                val candidates = listOfNotNull(lockedFrag, lockedFrag?.superClass)
                    .flatMap { it.methods }
                    .filter { it.paramCount == 0 && it.returnType?.name == List::class.java.name }
                    .flatMap { it.invokes }
                    .filter {
                        it.isMethod && !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.paramCount == 0 &&
                            it.returnType?.name == ArrayList::class.java.name
                    }
                    .distinctBy { it.descriptor }
                val notifInvokes = findMethod {
                    matcher { usingStrings("LastMessageStore/getLastMessagesForNotificationAfterReply") }
                }.singleOrNull()?.invokes?.map { it.descriptor }?.toSet().orEmpty()
                candidates.firstOrNull { it.descriptor in notifInvokes }
            }?.getMethodInstance(appContext.classLoader) ?: return

            XposedBridge.hookMethod(
                notifMethod,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (WhatsAppExtraPrivacyFlags.lockedChatsPrivacy) suppressLockedNotifs.set(true)
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        suppressLockedNotifs.remove()
                    }
                },
            )
            XposedBridge.hookMethod(
                lockedGetter,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (WhatsAppExtraPrivacyFlags.lockedChatsPrivacy && suppressLockedNotifs.get() == true) {
                            param.result = ArrayList<Any?>()
                        }
                    }
                },
            )
        }
    }
}
