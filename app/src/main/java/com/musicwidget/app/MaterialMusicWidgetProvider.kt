package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/**
 * The Material Design 3 home-screen widget.
 *
 * Same playback data and the same background / opacity preferences as the One
 * UI widget, but a different design: rounded-square art, M3 surface colours
 * (Material You on Android 12+) and an expressive play/pause FAB.
 *
 * v3.3.4 (1-2): 入口は One UI 版と同じく `goAsync()` ＋ 単一ワーカー
 * （[WidgetUpdater.runProviderAsync]）へ逃がす。
 */
class MaterialMusicWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val app = context.applicationContext
        val ids = appWidgetIds.copyOf()
        val pending = goAsync()
        WidgetUpdater.runProviderAsync(pending) {
            // Re-read the session so a widget added while the listener is not
            // running still shows the current track instead of "Apple Music".
            // v2.1-beta3.0.4: プロセスが切り替わった直後でも、最後に聴いていた曲を
            // 出せるように、先にディスクから戻しておく。
            NowPlaying.refresh(app)
            NowPlaying.restoreLast(context)
            // v3.2-bate14: プロセスが休止・再起動したあとは、メモリ上の歌詞が消えている。
            // 歌詞 ON なら、ここで取り直す（以前は曲が変わるまで出なかった）。
            LyricsRepository.ensure(context)
            for (id in ids) {
                WidgetUpdater.update(app, appWidgetManager, id, WidgetUpdater.Style.M3)
            }
        }
        MusicNotificationListener.requestProgressSync(app)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val app = context.applicationContext
        val options = Bundle(newOptions)
        val generation = optionsGeneration.next(appWidgetId)
        val pending = goAsync()
        WidgetUpdater.runProviderAsync(pending) {
            if (!optionsGeneration.isCurrent(appWidgetId, generation)) return@runProviderAsync
            WidgetUpdater.update(
                app,
                appWidgetManager,
                appWidgetId,
                options,
                WidgetUpdater.Style.M3
            )
        }
    }

    override fun onEnabled(context: Context) {
        val app = context.applicationContext
        val pending = goAsync()
        WidgetUpdater.runProviderAsync(pending) {
            NowPlaying.refresh(app)
            NowPlaying.restoreLast(context)
            LyricsRepository.ensure(context)
            WidgetUpdater.updateAll(app)
        }
        MusicNotificationListener.requestProgressSync(app)
    }

    override fun onDisabled(context: Context) {
        // Nothing long-lived to release here: the listener service manages itself.
    }

    companion object {
        /**
         * v3.3.4 (1-2 / 監査 P1): 連続リサイズで最新の options だけを処理するための世代。
         * appWidgetId ごとに分けている。
         */
        internal val optionsGeneration = PerWidgetGeneration()
    }
}
