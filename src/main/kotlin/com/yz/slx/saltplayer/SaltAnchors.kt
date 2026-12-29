/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package com.yz.slx.saltplayer

import com.hchen.hooktool.kt.argOrNull
import com.hchen.hooktool.kt.hook
import com.hchen.hooktool.reflect.Reflect
import com.hchen.superlyricx.plugin.api.AppHookContext
import com.hchen.superlyricx.plugin.api.TrackOverride
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.matchers.ClassMatcher
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Real track fields from Salt's own `com.salt.music.data.entry.Song`.
 *
 * Salt overwrites `MediaMetadata` title/artist with lyric lines once Bluetooth lyrics are on,
 * so the host metadata cannot be trusted for identity or core fallback.
 */
internal data class SaltSongMeta(
    val songId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
) {
    fun toTrackOverride(): TrackOverride? {
        val cleanTitle = title.takeIf { it.isNotBlank() }
        val cleanArtist = artist.takeIf { it.isNotBlank() }
        val cleanAlbum = album.takeIf { it.isNotBlank() }
        val cleanDuration = durationMs.takeIf { it > 0L }
        if (cleanTitle == null && cleanArtist == null && cleanAlbum == null && cleanDuration == null) {
            return null
        }
        return TrackOverride(
            title = cleanTitle,
            artist = cleanArtist,
            album = cleanAlbum,
            durationMs = cleanDuration,
        )
    }
}

/**
 * Salt Player (`com.salt.music`) hook anchors, ported from SuperLyric's `SaltAnchors`.
 *
 * Hooks two stable entry points on `MusicController`:
 * - `(LyricsDocument, String) void`: reads the raw `sourceText` field of the document, which is
 *   the host's untouched lyric text (before verbatim token trimming).
 * - `static void (..., Song, long, long, Long, ...)`: captures real title/artist/album/duration.
 *
 * `LyricsDocument` may be obfuscated, so it is located through DexKit using its `toString`
 * anchor `LyricsDocument(sourceText=`.
 */
internal class SaltAnchors(
    private val context: AppHookContext,
    private val listener: Listener,
) {
    interface Listener {
        fun onSong(song: SaltSongMeta)
        fun onLyrics(sourceText: String, songId: String)
    }

    private val logger = context.logger
    private val anchors = this

    @Volatile
    private var sourceField: Field? = null

    fun install(): Boolean {
        val documentClass = locateDocumentClass() ?: return false

        val stringFields = collectStringFields(documentClass)
        if (stringFields.isEmpty()) {
            logger.w("No String field found on ${documentClass.name}")
            return false
        }
        sourceField = findSourceTextField(stringFields)

        val controllerClass = loadClass(CONTROLLER_CLASS)
        if (controllerClass == null) {
            logger.w("$CONTROLLER_CLASS not found")
            return false
        }

        if (!installLyricEntryHook(controllerClass, documentClass)) {
            logger.w("No matching lyric entry method on MusicController")
            return false
        }

        installSongProbe(controllerClass)
        return true
    }

    private fun locateDocumentClass(): Class<*>? {
        val apkPath = context.applicationInfo.sourceDir
        if (apkPath.isNullOrBlank()) {
            logger.w("ApplicationInfo.sourceDir is blank")
            return null
        }

        val cache = context.dexKit.cacheFor(context.packageName, apkFingerprint(apkPath))
        cache.getString(DOCUMENT_CACHE_KEY)?.takeIf { it.isNotBlank() }?.let { cached ->
            loadClass(cached)?.let {
                logger.d("DexKit cache hit: $cached")
                return it
            }
            cache.remove(DOCUMENT_CACHE_KEY)
        }

        if (!context.dexKit.isAvailable()) {
            logger.w("DexKit native library unavailable in ${context.packageName}")
            return null
        }

        return runCatching {
            context.dexKit.open(apkPath).use { bridge ->
                val classes = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingEqStrings(DOCUMENT_ANCHOR),
                    ),
                )
                val chosen = classes.singleOrNull()
                if (chosen == null) {
                    logger.w("DexKit could not uniquely match anchor \"$DOCUMENT_ANCHOR\"")
                    return@use null
                }
                cache.putString(DOCUMENT_CACHE_KEY, chosen.name)
                logger.i("DexKit resolved LyricsDocument -> ${chosen.name} (cached)")
                loadClass(chosen.name)
            }
        }.onFailure { err ->
            logger.e("DexKit lookup failed for \"$DOCUMENT_ANCHOR\"", err)
        }.getOrNull()
    }

    private fun installLyricEntryHook(controllerClass: Class<*>, documentClass: Class<*>): Boolean {
        val target = controllerClass.declaredMethods.firstOrNull { method ->
            val params = method.parameterTypes
            params.size == 2 &&
                params[0] == documentClass &&
                params[1] == String::class.java &&
                method.returnType == Void.TYPE
        } ?: return false

        target.isAccessible = true
        hook(target) {
            after {
                val document = argOrNull<Any>(0) ?: return@after
                val field = anchors.sourceField ?: anchors.matchSourceTextField(document)?.also {
                    anchors.sourceField = it
                    anchors.logger.i("Resolved sourceText field via toString anchor: ${it.name}")
                } ?: return@after
                val sourceText = (field.get(document) as? String)?.trim().orEmpty()
                if (sourceText.isEmpty()) return@after
                val songId = argOrNull<String>(1)?.trim().orEmpty()
                anchors.listener.onLyrics(sourceText, songId)
            }
        }
        logger.i("Hooked ${controllerClass.name}.${target.name} lyric entry")
        return true
    }

    private fun installSongProbe(controllerClass: Class<*>) {
        val songClass = loadClass(SONG_CLASS)
        if (songClass == null) {
            logger.w("$SONG_CLASS not found")
            return
        }

        var hooked = 0
        for (method in controllerClass.declaredMethods) {
            if (!Modifier.isStatic(method.modifiers)) continue
            if (method.returnType != Void.TYPE) continue
            val songIndex = findSongCoreIndex(method.parameterTypes, songClass)
            if (songIndex < 0) continue

            method.isAccessible = true
            installSongHook(method, songIndex)
            hooked++
        }

        if (hooked == 0) {
            logger.w("Song callback signature not found; real track info unavailable")
        } else {
            logger.d("Hooked $hooked Song callback(s)")
        }
    }

    private fun installSongHook(method: Method, songIndex: Int) {
        hook(method) {
            after {
                val song = argOrNull<Any>(songIndex) ?: return@after
                anchors.reportSong(song)
            }
        }
    }

    /**
     * Returns the index of `Song` in the parameter list where `(Song, long, long, Long)` starts.
     * Captured receivers may precede it and flag parameters may follow it on R8-merged builds.
     */
    private fun findSongCoreIndex(params: Array<Class<*>>, songClass: Class<*>): Int {
        for (index in params.indices) {
            if (params[index] != songClass) continue
            if (index + 3 >= params.size) continue
            if (params[index + 1] == Long::class.java &&
                params[index + 2] == Long::class.java &&
                params[index + 3] == Long::class.javaObjectType
            ) {
                return index
            }
        }
        return -1
    }

    private fun reportSong(song: Any) {
        val songId = callString(song, "getId")
        if (songId.isEmpty()) {
            logger.w("Song.getId() unavailable; skipping track info for this callback")
            return
        }
        listener.onSong(
            SaltSongMeta(
                songId = songId,
                title = callString(song, "getTitle"),
                artist = callString(song, "getArtist"),
                album = callString(song, "getAlbum"),
                durationMs = callLong(song, "getDuration"),
            ),
        )
    }

    private fun findSourceTextField(stringFields: List<Field>): Field? {
        if (stringFields.size == 1) return stringFields.first()
        return stringFields.firstOrNull { it.name == "sourceText" }
    }

    /**
     * Identifies `sourceText` on multi-String-field documents by matching each field's value
     * against the rendered `LyricsDocument(sourceText=...)` text, independent of field renames.
     */
    private fun matchSourceTextField(document: Any): Field? {
        val rendered = document.toString()
        if (!rendered.startsWith(DOCUMENT_ANCHOR)) return null
        val rest = rendered.substring(DOCUMENT_ANCHOR.length)
        for (field in document.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            if (field.type != String::class.java) continue
            field.isAccessible = true
            val value = try {
                field.get(document) as? String
            } catch (ignored: IllegalAccessException) {
                continue
            }
            // Empty fields render as `sourceText=,` and would match any prefix; only match
            // non-empty values so an initial blank document cannot pin the wrong field.
            if (value.isNullOrEmpty()) continue
            if (rest.startsWith("$value,") || rest.startsWith("$value)")) {
                return field
            }
        }
        return null
    }

    private fun collectStringFields(clazz: Class<*>): List<Field> {
        val fields = ArrayList<Field>()
        for (field in clazz.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            if (field.type != String::class.java) continue
            field.isAccessible = true
            fields.add(field)
        }
        return fields
    }

    private fun apkFingerprint(apkPath: String): Long {
        val file = File(apkPath)
        return (file.length() shl 32) xor (file.lastModified() and 0xFFFF_FFFFL)
    }

    private fun loadClass(name: String): Class<*>? =
        runCatching { context.appClassLoader.loadClass(name) }
            .onFailure { logger.d("Class not loadable: $name (${it.message})") }
            .getOrNull()

    private fun callString(target: Any, methodName: String): String = runCatching {
        val method = Reflect.findMethodExactIfExists(target.javaClass, methodName) ?: return ""
        (Reflect.callMethod(method, target) as? String)?.trim().orEmpty()
    }.getOrDefault("")

    private fun callLong(target: Any, methodName: String): Long = runCatching {
        val method = Reflect.findMethodExactIfExists(target.javaClass, methodName) ?: return 0L
        when (val raw = Reflect.callMethod(method, target)) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull() ?: 0L
            else -> 0L
        }
    }.getOrDefault(0L)

    private companion object {
        const val DOCUMENT_CACHE_KEY = "salt_lyrics_document_class_v1"
        const val DOCUMENT_ANCHOR = "LyricsDocument(sourceText="
        const val SONG_CLASS = "com.salt.music.data.entry.Song"
        const val CONTROLLER_CLASS = "com.salt.music.service.MusicController"
    }
}
