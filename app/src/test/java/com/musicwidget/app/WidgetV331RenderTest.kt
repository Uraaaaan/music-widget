package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * v3.3.1 の確認用プレビュー（`-Dwidget.render.out=/workspace/previews/v3.3.1`）。
 *
 *  - at Music のグラフ（通常画面の右上グラフ）: 矢印が各バーの上端に沿うこと
 *  - at Music の共有カード: 最後の日が低いデータでも矢印が実データどおりであること
 *  - 更新履歴画面: 「最新バージョンを確認」UI と URL リンクの見え方
 *
 * Robolectric で描いたもので、実機の見た目ではない（実機確認は別）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WidgetV331RenderTest {

    private val dir = File(
        System.getProperty("widget.render.out") ?: "/workspace/previews/v3.3.1"
    ).apply { mkdirs() }

    private val context: android.content.Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
    }

    @After
    fun tearDown() {
        WidgetPrefs.reset(context)
        AppTheme.reset(context)
        MusicNowRepository.clear(context)
        MusicNowRepository.resetSessionForTest()
        NowPlaying.reset()
    }

    private fun write(bitmap: Bitmap, name: String) {
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun playSample() {
        val art = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        Canvas(art).apply {
            drawColor(0xFF2F5BFF.toInt())
            drawCircle(160f, 150f, 70f, android.graphics.Paint().apply { color = 0xFFFFD166.toInt() })
        }
        NowPlaying.isPlaying = true
        NowPlaying.applyMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "夜に駆ける")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "YOASOBI")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 261_000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
        NowPlaying.applyPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 80_000L, 1f)
                .build()
        )
    }

    /** 直近7日ぶんの再生履歴を作る（最後の日が低いパターン）。 */
    private fun seedWeek() {
        val day = 24L * 60L * 60L * 1000L
        val today = System.currentTimeMillis()
        val seconds = longArrayOf(900, 1800, 3600, 1500, 5400, 2700, 600)
        val songs = listOf(
            "夜に駆ける" to "YOASOBI", "群青" to "YOASOBI", "アイドル" to "YOASOBI",
            "斜陽" to "YOASOBI", "ハルジオン" to "YOASOBI", "三原色" to "YOASOBI",
            "祝福" to "YOASOBI"
        )
        var elapsed = 1_000_000L
        for (d in 0..6) {
            val start = today - (6 - d) * day
            val (title, artist) = songs[d]
            val total = seconds[d]
            var done = 0L
            while (done < total) {
                val chunk = minOf(20L, total - done)
                for (step in 0..chunk) {
                    val position = (step * 1_000L) % 240_000L
                    MusicNowRepository.observe(
                        context, title, artist, 240_000L, true, position,
                        nowMs = start + (done + step) * 1_000L,
                        elapsedMs = elapsed + step * 1_000L
                    )
                }
                elapsed += (chunk + 1) * 1_000L
                done += chunk + 1
                MusicNowRepository.onTrackChanged(context, title, artist, null)
            }
        }
        MusicNowRepository.resetSessionForTest()
    }

    private fun sampleSnapshot(): MusicNowRepository.MonthSnapshot =
        MusicNowRepository.MonthSnapshot(
            month = "2026-12",
            totalSeconds = 18_000L,
            totalPlays = 86,
            songs = listOf(
                MusicNowRepository.SongStat("夜に駆ける", "YOASOBI", 24, 5_000L),
                MusicNowRepository.SongStat("群青", "YOASOBI", 18, 4_100L),
                MusicNowRepository.SongStat("アイドル", "YOASOBI", 15, 3_400L),
                MusicNowRepository.SongStat("斜陽", "YOASOBI", 11, 2_600L),
                MusicNowRepository.SongStat("ハルジオン", "YOASOBI", 8, 1_900L)
            ),
            artists = listOf(
                MusicNowRepository.ArtistStat("YOASOBI", 60, 13_800L),
                MusicNowRepository.ArtistStat("Mrs. GREEN APPLE", 20, 3_300L),
                MusicNowRepository.ArtistStat("ヨルシカ", 6, 900L)
            )
        )

    // ------------------------------------------------------ 共有カード --//

    @Test
    fun previewsShareCardWithTheRealSevenDays() {
        val period = MusicNowRepository.Period.Month("2026-12")
        val day = 24L * 60L * 60L * 1000L
        val today = System.currentTimeMillis()
        // 7日目の値が低い週（以前はここだけ矢印が右上へ跳ねていた）。
        val lowLast = listOf(900L, 1800L, 3600L, 1500L, 5400L, 2700L, 600L)
            .mapIndexed { i, s -> MusicNowRepository.DayStat("2026-12-${10 + i}", s) }
        write(
            ShareCard.render(context, sampleSnapshot(), period, lowLast),
            "share-card-7days-last-low.png"
        )
        // 7日目が一番高い週。
        val highLast = listOf(600L, 1200L, 900L, 2400L, 1800L, 3600L, 5400L)
            .mapIndexed { i, s -> MusicNowRepository.DayStat("2026-12-${10 + i}", s) }
        write(
            ShareCard.render(context, sampleSnapshot(), period, highLast),
            "share-card-7days-last-high.png"
        )
        // 念のため today を使った変種も（未使用警告を避ける目的ではなく自然な日付で）。
        assert(today > day)
    }

    // ------------------------------------------------ at Music 画面 --//

    @Test
    fun previewsAtMusicGraph() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        playSample()
        WidgetPrefs.setAtMusicEnabled(activity, true)
        seedWeek()
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        val state = AppState(activity).also {
            it.selectTab(MainTab.MUSIC_NOW)
        }
        render(activity, {
            MainScreen(state)
        }, "at-music-graph.png", 1.0f)
        activity.finish()
    }

    // ------------------------------------------------- 更新履歴画面 --//

    @Test
    fun previewsUpdateHistoryScreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        AppTheme.setMode(activity, AppTheme.MODE_LIGHT)
        AppTheme.setColor(activity, AppTheme.COLOR_BLUE)
        val plain = AppState(activity)
        render(activity, {
            SettingsScreen(plain, Route.UPDATES)
        }, "update-history-default.png", 1.0f)
        // 新しい版が見つかった状態（「更新の詳細を見る」が出る）。
        val withUpdate = AppState(activity).also {
            it.setUpdateForPreview(
                UpdateInfo(
                    tagName = "v3.3.2",
                    versionName = "3.3.2",
                    body = "テスト用",
                    htmlUrl = "https://github.com/Uraaaaan/music-widget/releases/tag/v3.3.2"
                )
            )
        }
        render(activity, {
            SettingsScreen(withUpdate, Route.UPDATES)
        }, "update-history-available.png", 1.0f)
        // ダークテーマでも確認する。
        AppTheme.setMode(activity, AppTheme.MODE_DARK)
        val dark = AppState(activity)
        render(activity, {
            SettingsScreen(dark, Route.UPDATES)
        }, "update-history-dark.png", 1.0f)
        activity.finish()
    }

    private fun render(
        activity: MainActivity,
        content: @androidx.compose.runtime.Composable () -> Unit,
        name: String,
        heightScale: Float
    ) {
        val view = ComposeView(activity)
        view.setContent {
            WidgetAppTheme(themeVersion = 0) {
                Surface(Modifier.fillMaxSize()) {
                    content()
                }
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val dm = activity.resources.displayMetrics
        val w = dm.widthPixels
        val h = (dm.heightPixels * heightScale).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.rgb(52, 58, 68))
            view.draw(this)
        }
        write(out, name)
    }
}
