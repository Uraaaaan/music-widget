package com.musicwidget.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/**
 * v2.1-beta3.0.1: 万一アプリが落ちたときに、**何が起きたかが分かる画面**。
 *
 * ここだけは Compose も AppCompat も Material も使わない（素の Activity +
 * ScrollView + TextView + ボタンだけ）。アプリ本体がどんな理由で落ちても、
 * この画面は出せるようにしておきたいので、文字もレイアウト XML も使わずに
 * コードで組み立てている。画面の内容は長押しで選択でき、「エラーをコピー」で
 * クリップボードに入る（そのまま Pickle に貼って送れる）。
 *
 * v3.3（指示書 1章）: 戻る操作を `onBackPressed()` のオーバーライドではなく
 * `OnBackPressedDispatcher`（[OnBackPressedCallback]）で受ける。Android 13 以降の
 * 予測型「戻る」ジェスチャーでも、この画面だけを閉じる（アプリ本体へ戻さない）。
 * そのため継承元だけ [ComponentActivity] にした。Compose も AppCompat も使わない
 * （画面は今までどおり素の View で組み立てる）。
 */
class CrashActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TEXT = "extra_crash_text"

        /** クラッシュ直後に開く用。失敗したら何も起きない。 */
        fun launch(context: Context, text: String?): Boolean = try {
            val intent = if (text == null) {
                Intent(context, CrashActivity::class.java)
            } else {
                Intent(context, CrashActivity::class.java).putExtra(EXTRA_TEXT, text)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }

    /** コピーする本文（バージョン行を除いたもの）。 */
    private var body: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // まず画面を出す。中身の読み込みで落ちても白い画面は残るように。
        // v3.2: 外部入力（Intent Extra と保存ファイル）は長さに上限を設けて
        // 画面に出す（異常に大きいテキストで固まらない）。
        // v3.2.1: ファイルは最初から上限つきで読む（`take()` の前に全体を
        // 読み込まない）。Intent の本文も同じ上限で切る。
        body = (intent?.getStringExtra(EXTRA_TEXT)?.take(SafeInput.MAX_CRASH_CHARS)
            ?: CrashStore.read(this, SafeInput.MAX_CRASH_CHARS)
            ?: "エラー内容を読み取れませんでした。")
            .take(SafeInput.MAX_CRASH_CHARS)
        CrashStore.markSeen(this)
        val shown = CrashStore.body(body)
        body = shown
        try {
            setContentView(buildUi(shown))
        } catch (t: Throwable) {
            val fallback = TextView(this).apply {
                text = shown
                setTextIsSelectable(true)
                setTextColor(Color.BLACK)
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                textSize = 12f
                typeface = Typeface.MONOSPACE
            }
            setContentView(ScrollView(this).apply { addView(fallback) })
        }
        // v3.3: 戻る（ボタン・ジェスチャーとも）でこの画面だけを閉じる。
        // アプリ本体（MainActivity）へは戻さない。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finish()
            }
        })
    }

    // ------------------------------------------------------------------ 画面 --

    private fun buildUi(bodyText: String): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(18), dp(22), dp(18), dp(14))
        }

        root.addView(TextView(this).apply {
            setText("アプリが落ちました")
            setTextColor(Color.rgb(0x1B, 0x1B, 0x1F))
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
        })

        root.addView(TextView(this).apply {
            setText(
                "下がエラーの内容です。「エラーをコピー」を押して Pickle に送るか、" +
                    "「エラーをコピーして問い合わせを開く」からお問い合わせフォームに貼り付けて送ってください。"
            )
            setTextColor(Color.rgb(0x5A, 0x5F, 0x67))
            textSize = 13f
            setPadding(0, dp(6), 0, dp(8))
        })

        // v3.2-bate15: 診断情報の削除は「設定 > その他 > リセット」へ移した
        // （エラー画面は、起きたことを伝えてコピーするだけの3ボタンに戻す）。
        root.addView(TextView(this).apply {
            setText("この内容は端末内に保存されています。消したいときは「設定 > その他 > リセット」の「エラーログを削除」から削除できます。")
            setTextColor(Color.rgb(0x5A, 0x5F, 0x67))
            textSize = 12f
            setPadding(0, 0, 0, dp(10))
        })

        val scroller = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(0xF4, 0xF5, 0xF7))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val logText = TextView(this).apply {
            setText(bodyText)
            setTextColor(Color.rgb(0x1B, 0x1B, 0x1F))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            movementMethod = ScrollingMovementMethod()
        }
        scroller.addView(
            logText,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        root.addView(
            scroller,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        // v3.3.6: エラー全文をコピーしたうえで、アプリ内のお問い合わせフォーム（Google フォーム）を
        // ブラウザで開くボタン。4つになると横一列では狭いので、この1つだけを別の行に置く。
        val inquire = Button(this).apply {
            text = "エラーをコピーして問い合わせを開く"
            isAllCaps = false
            setOnClickListener { copyAndOpenInquiry() }
        }
        root.addView(
            inquire,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        // v3.2-bate15: 元の3ボタン（コピー / 開き直す / 閉じる）に戻した。
        // 「診断情報を削除」は「設定 > その他 > リセット」へ移動。
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }

        val copy = Button(this).apply {
            text = "エラーをコピー"
            isAllCaps = false
            setOnClickListener { copyToClipboard() }
        }
        buttons.addView(
            copy,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val retry = Button(this).apply {
            text = "開き直す"
            isAllCaps = false
            setOnClickListener { reopenApp() }
        }
        buttons.addView(
            retry,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val close = Button(this).apply {
            text = "閉じる"
            isAllCaps = false
            setOnClickListener { finish() }
        }
        buttons.addView(
            close,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(buttons)
        return root
    }

    // ---------------------------------------------------------------- 操作 --

    /** エラー全文をクリップボードへ入れる（成功したら true。落ちない）。 */
    private fun copyBodyToClipboard(): Boolean = try {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Apple Music Widget crash", body))
        true
    } catch (t: Throwable) {
        false
    }

    private fun copyToClipboard() {
        val copied = copyBodyToClipboard()
        Toast.makeText(
            this,
            if (copied) "コピーしました" else "コピーできませんでした",
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * v3.3.6: エラー全文をコピーしてから、アプリの「バグ報告・お問い合わせ」フォームを
     * ブラウザで開く。フォームが開けなくても（ブラウザが無い等）この画面は落ちない。
     */
    private fun copyAndOpenInquiry() {
        val copied = copyBodyToClipboard()
        Toast.makeText(
            this,
            if (copied) {
                "エラー内容をコピーしました。フォーム本文に貼り付けてください"
            } else {
                "コピーできませんでした"
            },
            Toast.LENGTH_LONG
        ).show()
        try {
            SupportForm.open(this)
        } catch (t: Throwable) {
            // 開けなければこの画面に留まる（SupportForm.open がトーストで知らせる）。
        }
    }

    private fun reopenApp() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
        } catch (t: Throwable) {
            // 開けなければこの画面に留まる。
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
