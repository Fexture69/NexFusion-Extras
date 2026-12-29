package io.github.a092devs.nexfusion.extras.instagram

import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.inputmethod.InputContentInfo
import io.github.a092devs.nexfusion.PatchExecutor
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.compat.XC_MethodHook
import io.github.a092devs.nexfusion.compat.XposedBridge
import io.github.a092devs.nexfusion.compat.XposedHelpers
import io.github.a092devs.nexfusion.morphe.findMethodDirect
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque

private const val KG_MIME_GIF = "image/gif"
private const val KG_ANIMATED_ENDPOINT = "direct_v2/threads/broadcast/animated_image_attachment/"
private const val KG_PHOTO_ENDPOINT = "direct_v2/threads/broadcast/photo_attachment/"

/** DM composer content listener that checks for image/gif and emits "unsupportedGifError". */
internal val ig_composerContentListenerMethod = findMethodDirect {
    findMethod {
        matcher {
            returnType = "boolean"
            usingStrings("image/gif", "unsupportedGifError")
        }
    }.first()
}

/** Request builder referencing the deprecated animated_image_attachment DM endpoint. */
internal val ig_directAnimatedSendMethod = findMethodDirect {
    findMethod {
        matcher {
            usingStrings(KG_ANIMATED_ENDPOINT)
        }
    }.first()
}

/**
 * Runtime hooks for sending GIFs committed from Android keyboards in Instagram DMs.
 * Ported from crimera/piko (GPL-3.0) — replaces Instagram's "Tap the sticker icon to find and send GIFs."
 * refusal by letting keyboard GIFs enter the standard image commit path while preserving GIF bytes
 * and rewriting deprecated animated-attachment requests.
 */
internal object KeyboardGif {
    private const val GIF_EXT = ".gif"
    private const val MAX_GIF_BYTES = 15 * 1024 * 1024
    private const val MAX_GIF_FILES = 8

    private val pendingFiles = ArrayDeque<File>()

    fun install(executor: PatchExecutor) {
        installComposerUnblock(executor)
        installEndpointRewrite(executor)
    }

    private fun installComposerUnblock(executor: PatchExecutor) {
        val context = executor.appContext
        val inComposer = ThreadLocal<Boolean>()
        runCatching {
            val listenerMethod = with(executor) { ::ig_composerContentListenerMethod.method }
            XposedBridge.hookMethod(listenerMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    inComposer.set(true)
                    runCatching {
                        val content = param.args.firstOrNull() ?: return@runCatching
                        captureFromContentObject(context, content)
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    inComposer.remove()
                }
            })

            XposedHelpers.findAndHookMethod(
                ClipDescription::class.java,
                "hasMimeType",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (inComposer.get() == true && KG_MIME_GIF.equals(param.args[0] as? String, ignoreCase = true)) {
                            param.result = false
                        }
                    }
                },
            )
        }.onFailure {
            PatcherLog.info(it) { "NexFusion Instagram: Send keyboard GIFs composer hook skipped" }
        }
    }

    private fun installEndpointRewrite(executor: PatchExecutor) {
        runCatching {
            val sendMethod = with(executor) { ::ig_directAnimatedSendMethod.method }
            XposedBridge.hookMethod(sendMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val args = param.args ?: return
                    for (i in args.indices) {
                        val s = args[i] as? String ?: continue
                        if (s.contains(KG_ANIMATED_ENDPOINT)) {
                            args[i] = s.replace(KG_ANIMATED_ENDPOINT, KG_PHOTO_ENDPOINT)
                        }
                    }
                }
            })
        }.onFailure {
            PatcherLog.info(it) { "NexFusion Instagram: animated_image_attachment rewrite skipped" }
        }
    }

    private fun captureFromContentObject(context: Context, content: Any) {
        val uri: Uri?
        val desc: ClipDescription?
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1 && content is InputContentInfo -> {
                uri = content.contentUri
                desc = content.description
            }
            else -> {
                uri = runCatching { XposedHelpers.callMethod(content, "getContentUri") as? Uri }.getOrNull()
                desc = runCatching { XposedHelpers.callMethod(content, "getDescription") as? ClipDescription }.getOrNull()
            }
        }
        if (uri == null || desc?.hasMimeType(KG_MIME_GIF) != true) return
        val bytes = readGifBytes(context, uri) ?: return
        var file: File? = null
        runCatching {
            file = File.createTempFile("direct_temp_photo_", GIF_EXT, context.cacheDir)
            FileOutputStream(file).use { it.write(bytes) }
            synchronized(pendingFiles) {
                pendingFiles.addLast(file!!)
                while (pendingFiles.size > MAX_GIF_FILES) {
                    pendingFiles.removeFirst().delete()
                }
            }
            file = null
        }.onFailure {
            file?.delete()
            PatcherLog.info(it) { "NexFusion Instagram: failed to cache keyboard GIF" }
        }
    }

    private fun readGifBytes(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var read: Int
            while (input.read(buf).also { read = it } != -1) {
                out.write(buf, 0, read)
                if (out.size() > MAX_GIF_BYTES) return null
            }
            val data = out.toByteArray()
            val isRealGif = data.size >= 6 &&
                data[0] == 'G'.code.toByte() &&
                data[1] == 'I'.code.toByte() &&
                data[2] == 'F'.code.toByte() &&
                data[3] == '8'.code.toByte()
            if (isRealGif) data else null
        }
    }.getOrNull()
}
