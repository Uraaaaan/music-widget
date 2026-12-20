package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import kotlin.math.roundToInt

/**
 * v4.0-beta1.0: for Tab ウィジェット（タブレットの横広ホーム画面向けの大型ウィジェット）。
 *
 * レイアウトは [R.layout.widget_tab] の1つだけ（4×2 / 4×3 / 4×4 はリサイズで伸び縮みする）。
 *  - 左: 大きなジャケット
 *  - 中央: 曲名・アーティスト名・進捗バー・操作ボタン（前へ / 再生・一時停止 / 次へ）
 *  - 右: 同期する歌詞（前・現在・次）。**日本語が選ばれていて歌詞が ON のときだけ**表示する。
 *    日本語以外が選ばれているときは歌詞エリア自体を出さない（[AppLanguage.lyricsVisible]）。
 *
 * 操作ボタンは既存のウィジェットと同じ [WidgetUpdater.actionIntent]（MediaActionReceiver）を、
 * タップでの起動は [PlayerLaunch.clickIntent] を使う。
 */
object TabWidgetUpdater {

    private const val RC_PREV = 2101
    private const val RC_TOGGLE = 2102
    private const val RC_NEXT = 2103

    private fun manager(context: Context): AppWidgetManager? =
        AppWidgetManager.getInstance(context.applicationContext)

    private fun component(context: Context): ComponentName =
        ComponentName(context.applicationContext, TabMusicWidgetProvider::class.java)

    fun widgetIds(context: Context): IntArray {
        return try {
            manager(context)?.getAppWidgetIds(component(context)) ?: IntArray(0)
        } catch (t: Throwable) {
            IntArray(0)
        }
    }

    fun hasPlaced(context: Context): Boolean = widgetIds(context).isNotEmpty()

    fun updateAll(context: Context) {
        val app = context.applicationContext
        val manager = manager(app) ?: return
        val ids = widgetIds(app)
        if (ids.isEmpty()) return
        for (id in ids) {
            try {
                manager.updateAppWidget(id, buildViews(app))
            } catch (t: Throwable) {
                // 1つの失敗でほかを止めない。
            }
        }
    }

    fun updateWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
        val app = context.applicationContext
        try {
            manager.updateAppWidget(appWidgetId, buildViews(app))
        } catch (t: Throwable) {
            // 次の更新で追いつく。
        }
    }

    /**
     * 1秒ティック用。進捗バーと歌詞の文字だけを部分的に更新する。
     * タブウィジェットが置かれていなければ何もしない。
     */
    fun tick(context: Context) {
        val app = context.applicationContext
        val manager = manager(app) ?: return
        val ids = widgetIds(app)
        if (ids.isEmpty()) return
        try {
            val partial = RemoteViews(app.packageName, R.layout.widget_tab)
            // 歌詞: 日本語が選ばれていて歌詞が ON のときだけ。
            val lyricsAllowed = AppLanguage.lyricsVisible(app) && WidgetPrefs.showLyrics(app)
            val window = if (lyricsAllowed) LyricsRepository.currentWindow(app, 3) else null
            if (window != null && !window.isEmpty) {
                partial.setViewVisibility(R.id.tab_lyrics_block, View.VISIBLE)
                partial.setTextViewText(R.id.tab_lyric_prev, window.prev)
                partial.setTextViewText(R.id.tab_lyric_now, window.current)
                partial.setTextViewText(R.id.tab_lyric_next, window.next)
            } else {
                partial.setViewVisibility(R.id.tab_lyrics_block, View.GONE)
            }
            val fraction = NowPlaying.progressFraction()
            if (fraction >= 0f) {
                partial.setViewVisibility(R.id.tab_progress, View.VISIBLE)
                partial.setProgressBar(
                    R.id.tab_progress,
                    1000,
                    (fraction.coerceIn(0f, 1f) * 1000f).roundToInt(),
                    false
                )
            } else {
                partial.setViewVisibility(R.id.tab_progress, View.GONE)
            }
            for (id in ids) {
                try {
                    manager.partiallyUpdateAppWidget(id, partial)
                } catch (t: Throwable) {
                    // ignore
                }
            }
        } catch (t: Throwable) {
            // 部分更新に失敗しても次の全体更新で追いつく。
        }
    }

    /** タブウィジェット1枚ぶんの RemoteViews を組み立てる。 */
    internal fun buildViews(context: Context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_tab)
        val title = NowPlaying.title.ifBlank { context.getString(R.string.widget_idle_title) }
        views.setTextViewText(R.id.tab_title, title)
        val artist = NowPlaying.artist
        views.setTextViewText(R.id.tab_artist, artist)
        views.setViewVisibility(R.id.tab_artist, if (artist.isBlank()) View.GONE else View.VISIBLE)

        // ジャケット（丸みのある四角に切り抜く）。
        val art = try {
            NowPlaying.albumArtFor(NowPlaying.title, NowPlaying.artist)
        } catch (t: Throwable) {
            null
        }
        if (art != null) {
            try {
                views.setImageViewBitmap(
                    R.id.tab_art,
                    WidgetUpdater.shaped(art, M3Style.ART_SQUIRCLE, 320)
                )
            } catch (t: Throwable) {
                views.setImageViewResource(R.id.tab_art, R.drawable.art_placeholder_m3_square)
            }
        } else {
            views.setImageViewResource(R.id.tab_art, R.drawable.art_placeholder_m3_square)
        }

        // 再生 / 一時停止アイコン。
        views.setImageViewResource(
            R.id.tab_toggle,
            if (NowPlaying.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )

        // 進捗バー。
        val fraction = NowPlaying.progressFraction()
        if (fraction >= 0f) {
            views.setViewVisibility(R.id.tab_progress, View.VISIBLE)
            views.setProgressBar(
                R.id.tab_progress,
                1000,
                (fraction.coerceIn(0f, 1f) * 1000f).roundToInt(),
                false
            )
        } else {
            views.setViewVisibility(R.id.tab_progress, View.GONE)
        }

        // 歌詞: 日本語が選ばれていて歌詞が ON のときだけ表示する。
        val lyricsAllowed = AppLanguage.lyricsVisible(context) && WidgetPrefs.showLyrics(context)
        val window = if (lyricsAllowed) {
            try {
                LyricsRepository.currentWindow(context, 3)
            } catch (t: Throwable) {
                null
            }
        } else {
            null
        }
        if (window != null && !window.isEmpty) {
            views.setViewVisibility(R.id.tab_lyrics_block, View.VISIBLE)
            views.setTextViewText(R.id.tab_lyric_prev, window.prev)
            views.setTextViewText(R.id.tab_lyric_now, window.current)
            views.setTextViewText(R.id.tab_lyric_next, window.next)
        } else {
            views.setViewVisibility(R.id.tab_lyrics_block, View.GONE)
        }

        // 操作ボタン（既存のウィジェットと同じ経路）。
        try {
            views.setOnClickPendingIntent(
                R.id.tab_prev,
                WidgetUpdater.actionIntent(context, WidgetUpdater.ACTION_PREVIOUS, RC_PREV)
            )
            views.setOnClickPendingIntent(
                R.id.tab_toggle,
                WidgetUpdater.actionIntent(context, WidgetUpdater.ACTION_TOGGLE, RC_TOGGLE)
            )
            views.setOnClickPendingIntent(
                R.id.tab_next,
                WidgetUpdater.actionIntent(context, WidgetUpdater.ACTION_NEXT, RC_NEXT)
            )
        } catch (t: Throwable) {
            // ボタンが付けられなくても表示は保つ。
        }
        // ジャケット・曲名のタップで再生中の音楽アプリを開く。
        try {
            val pkg = NowPlaying.packageName
            if (WidgetPrefs.isPlayerEnabled(context, pkg)) {
                PlayerLaunch.clickIntent(context, pkg)?.let { open ->
                    views.setOnClickPendingIntent(R.id.tab_art, open)
                    views.setOnClickPendingIntent(R.id.tab_title, open)
                    views.setOnClickPendingIntent(R.id.tab_root, open)
                }
            }
        } catch (t: Throwable) {
            // ignore
        }
        return views
    }
}
