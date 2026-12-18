package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/**
 * The One UI style home-screen widget (capsule in 1 row, squircle card in 2).
 *
 * All of the drawing (including the chosen background, the capsule / card shape
 * and the per-size layouts One UI reflows during a resize) lives in
 * [WidgetUpdater], so every entry point below goes through the same code.
 *
 * v3.3.4 (1-2): `onUpdate` / `onEnabled` / `onAppWidgetOptionsChanged` は
 * `goAsync()` で単一ワーカー（[WidgetUpdater.runProviderAsync]）へ逃がす。
 * メインスレッドでセッション IPC・PNG デコード・6サイズ分の描画をしない（ANR 対策）。
 */
class MusicWidgetProvider : AppWidgetProvider() {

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
                WidgetUpdater.update(app, appWidgetManager, id, WidgetUpdater.Style.ONE_UI)
            }
        }
        // 1秒更新の開始はワーカーと順序に依存しない（進捗ティッカー側で1本に整える）。
        MusicNotificationListener.requestProgressSync(app)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        // Android 12+ reflows from the size map inside WidgetUpdater; this is the
        // path that also handles older versions after the user lets go.
        // v3.3.4 (1-2 / 監査 P1): Bundle をコピーしてワーカーへ渡す。同じ appWidgetId の
        // 連続リサイズでは最新の1件だけを処理し、古い options の処理は捨てる。
        // 世代は appWidgetId ごとに分かれているので、別のウィジェットの更新を巻き込まない。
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
                WidgetUpdater.Style.ONE_UI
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
         * appWidgetId ごとに分けている（同じプロバイダに複数置いても互いに干渉しない）。
         */
        internal val optionsGeneration = PerWidgetGeneration()
    }
}
