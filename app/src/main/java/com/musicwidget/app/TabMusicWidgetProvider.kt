package com.musicwidget.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/**
 * v4.0-beta1.0: for Tab ウィジェット（タブレットの横広ホーム画面向けの大型ウィジェット）。
 *
 * 左に大きなジャケット、中央に曲情報・進捗・操作ボタン、右に同期歌詞（日本語時のみ）。
 * 描画は [TabWidgetUpdater] が行う。既存の One UI / Material 3 のウィジェットとは
 * 別のプロバイダなので、今までのウィジェットの見た目・動作には影響しない。
 */
class TabMusicWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val app = context.applicationContext
        val ids = appWidgetIds.copyOf()
        val pending = goAsync()
        WidgetUpdater.runProviderAsync(pending) {
            NowPlaying.refresh(app)
            NowPlaying.restoreLast(context)
            if (AppLanguage.lyricsVisible(app)) LyricsRepository.ensure(context)
            for (id in ids) {
                TabWidgetUpdater.updateWidget(app, appWidgetManager, id)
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
        val pending = goAsync()
        WidgetUpdater.runProviderAsync(pending) {
            TabWidgetUpdater.updateWidget(app, appWidgetManager, appWidgetId)
        }
    }

    override fun onEnabled(context: Context) {
        val app = context.applicationContext
        val pending = goAsync()
        WidgetUpdater.runProviderAsync(pending) {
            NowPlaying.refresh(app)
            NowPlaying.restoreLast(context)
            if (AppLanguage.lyricsVisible(app)) LyricsRepository.ensure(context)
            TabWidgetUpdater.updateAll(app)
        }
        MusicNotificationListener.requestProgressSync(app)
    }
}
