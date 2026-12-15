package com.musicwidget.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.ViewFlipper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * v3.2-bate5（2026-12-07）の回帰テスト。
 *
 *  - 版・更新のお知らせ／更新履歴が bate5
 *  - 「フェード切り替え」ON/OFF・速さ 3 種・旧「段階」の移行
 *  - 速さごとの標準 ViewFlipper を RemoteViews.addView で差し込むこと
 *    （カスタム View を使わない）
 *  - 歌詞の取得（v3.2-bate13 で KuGou / NetEase を削除し、LRCLIB のみ）
 *  - 歌詞の現在の行が最大2行に折り返されるレイアウト
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetV32B5Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        WidgetPrefs.reset(context)
        NowPlaying.reset()
    }

    // ------------------------------------------------------- 版・お知らせ --//

    @Test
    fun theVersionAndChangelogAreForTheCurrentBuild() {
        assertEquals("3.3-beta7", BuildConfig.VERSION_NAME)
        assertEquals(61, BuildConfig.VERSION_CODE)

        // v3.2: 現在の更新ダイアログ／更新履歴は v3.2 の内容。
        val body = context.getString(R.string.update_32_changes)
        assertTrue("at Music の修正が書かれていない", body.contains("at Music"))
        assertTrue("新機能が書かれていない", body.contains("新機能"))
        assertTrue("プライバシーの更新が書かれていない", body.contains("プライバシー"))
        assertTrue(
            "前の版からの説明が bate14 になっていない",
            context.getString(R.string.update_dialog_title, BuildConfig.VERSION_NAME).contains("v" + BuildConfig.VERSION_NAME)
        )
        assertTrue(
            "更新履歴の見出しがいまの版になっていない",
            context.getString(R.string.updates_subtitle, BuildConfig.VERSION_NAME)
                .contains(BuildConfig.VERSION_NAME)
        )
    }

    @Test
    fun widgetLayoutsNoLongerContainAnyCustomView() {
        val dir = layoutDir()
        val files = dir.listFiles { f -> f.name.endsWith(".xml") } ?: emptyArray()
        for (file in files) {
            assertFalse(
                "${file.name} にカスタム View（WidgetFadeFlipper）が残っている",
                file.readText().contains("WidgetFadeFlipper")
            )
        }
    }

    // ---------------------------------------------------------------- 歌詞 --//

    @Test
    fun lrclibSearchPrefersTheClosestDurationAndKana() {
        val body = """
            [
              {"syncedLyrics":"[00:01.00]I love you","duration":300.0},
              {"syncedLyrics":"[00:01.00]沈むように溶けて","duration":213.0},
              {"syncedLyrics":"[00:01.00]全然ちがう歌詞","duration":999.0}
            ]
        """.trimIndent()
        val picked = LyricsSource.parseSearchResponse(body, 213_000L, "夜に駆ける", "YOASOBI")
        assertNotNull(picked)
        assertTrue("長さが近い候補を選んでいない: $picked", picked!!.contains("沈むように"))

        // syncedLyrics の無い応答・壊れた JSON は null。
        assertNull(LyricsSource.parseSearchResponse("[]"))
        assertNull(LyricsSource.parseSearchResponse("not json"))
    }

    @Test
    fun lyricsStopAtTheFirstLrclibHit() {
        val calls = ArrayList<String>()
        val fetch: (String) -> String? = { url ->
            calls.add(url)
            if (url.contains("lrclib.net/api/get")) {
                """{"syncedLyrics":"[00:01.00]沈むように\n[00:02.00]二人だけの空"}"""
            } else {
                null
            }
        }
        val hit = LyricsRepository.fetchLyrics("夜に駆ける", "YOASOBI", "", 213_000L, fetch)
        assertNotNull(hit)
        assertTrue(hit!!.contains("沈むように"))
        // /api/get で見つかったら、それ以上は問い合わせない。
        assertEquals(1, calls.size)
        assertTrue(calls[0].startsWith("https://lrclib.net/api/get"))
    }

    @Test
    fun lrclibIsTheOnlySource() {
        val calls = ArrayList<String>()
        val fetch: (String) -> String? = { url ->
            calls.add(url)
            null
        }
        val hit = LyricsRepository.fetchLyrics("夜に駆ける", "YOASOBI", "", 260_000L, fetch)
        assertNull(hit)
        // get → search の2回（表記ゆれが無い曲名なので3回目は無い）。
        // KuGou / NetEase は呼ばない。
        assertEquals(2, calls.size)
        assertTrue(calls.all { it.startsWith("https://lrclib.net/") })
        assertFalse(calls.any { it.contains("kugou") || it.contains("163.com") })
        assertTrue(calls[1].startsWith("https://lrclib.net/api/search"))
    }

    @Test
    fun creditLinesFromLrclibAreKept() {
        // v3.2-bate13: クレジット行（作詞・作曲・編曲）は意図的に削除しない。
        val raw = "[00:00.00]作詞：Ayase\n[00:01.00]作曲：Ayase\n[00:02.00]沈むように溶けてゆくように"
        val lines = Lrc.parse(raw)
        assertEquals(3, lines.size)
        assertEquals("作詞：Ayase", lines[0].text)
        assertEquals("作曲：Ayase", lines[1].text)
        assertEquals("沈むように溶けてゆくように", lines[2].text)
    }

    @Test
    fun canvasLyricsWrapToTwoLinesOnlyWhenThereIsRoom() {
        val long = "君の名前を何度も呼んだ夜の向こう側で"
        val (size, lines) = M3Canvas.lyricSizeAndLines(
            text = long, width = 80f, room = 40f, maxSize = 12f, hasNext = true
        )
        assertEquals("幅に収まらない行が2行になっていない", 2, lines)
        assertTrue("2行のときは文字を少し小さくする: $size", size <= 12f)
        assertTrue(size >= 7f)

        // 1行で収まる行は、これまでどおり1行。
        val (_, shortLines) = M3Canvas.lyricSizeAndLines(
            text = "短い行", width = 80f, room = 40f, maxSize = 12f, hasNext = true
        )
        assertEquals(1, shortLines)

        // 2行ぶんの高さが無ければ、1行のまま（「…」で省略）。
        val (_, tightLines) = M3Canvas.lyricSizeAndLines(
            text = long, width = 80f, room = 10f, maxSize = 12f, hasNext = true
        )
        assertEquals(1, tightLines)
    }

    // ------------------------------------------------------- 歌詞の折り返し --//

    @Test
    fun nowLineAllowsTwoLinesInTheTwoRowLayouts() {
        val dir = layoutDir()
        for (name in listOf(
            "widget_2x2_lyrics.xml", "widget_2x3.xml", "widget_2x4.xml",
            "widget_m3_2x2.xml", "widget_m3_2x3.xml", "widget_m3_2x4.xml"
        )) {
            val text = File(dir, name).readText()
            val start = text.indexOf("@+id/widget_lyric_now")
            assertTrue("$name に widget_lyric_now が無い", start >= 0)
            val block = text.substring(start, (start + 900).coerceAtMost(text.length))
            assertTrue(
                "$name の現在の行が maxLines=2 になっていない",
                block.contains("android:maxLines=\"2\"")
            )
        }
    }

    // ------------------------------------------------------------ helpers --//

    private fun options(width: Int, height: Int): Bundle = Bundle().apply {
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
    }

    private fun px(dp: Float): Int =
        (dp * context.resources.displayMetrics.density).toInt()

    private fun solid(size: Int, color: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return bitmap
    }

    private fun prepareNowPlaying(title: String, artist: String) {
        NowPlaying.applyMetadata(
            android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, 213_000L)
                .build()
        )
        NowPlaying.applyPlaybackState(
            android.media.session.PlaybackState.Builder()
                .setState(android.media.session.PlaybackState.STATE_PLAYING, 1_000L, 1f)
                .build()
        )
    }

    private fun layoutDir(): File {
        val root = listOf(
            File("src/main/res"), File("app/src/main/res"), File("../app/src/main/res")
        ).firstOrNull { it.isDirectory }
        assertNotNull("res フォルダが見つからない", root)
        return File(root, "layout")
    }
}
