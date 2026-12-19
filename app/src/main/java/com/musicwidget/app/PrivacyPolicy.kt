package com.musicwidget.app

import android.content.Context
import androidx.annotation.StringRes

/**
 * v3.3.5: アプリ内プライバシーポリシーの本文。
 *
 * 本文が長くなり、1つの string リソースにすると aapt2 の文字列サイズ上限
 * （UTF-8 で 32KB）を超えて `STRING_TOO_LARGE` に置き換えられてしまうため、
 * 章の切れ目で3つの string リソース（privacy_body_1〜3）に分けて持ち、
 * 表示とテストではここで連結する。本文そのものは従来どおり1続きの文章。
 */
object PrivacyPolicy {

    @StringRes
    private val PART_IDS = intArrayOf(
        R.string.privacy_body_1,
        R.string.privacy_body_2,
        R.string.privacy_body_3
    )

    /** 連結した本文（privacy_body_1 + privacy_body_2 + privacy_body_3）。 */
    fun body(context: Context): String = buildString {
        for (id in PART_IDS) append(context.getString(id))
    }
}
