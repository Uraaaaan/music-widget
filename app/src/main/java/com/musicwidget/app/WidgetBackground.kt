package com.musicwidget.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader

/**
 * ウィジェットの背景ビットマップ（ジャケ写ぼかし・ガラス）。
 *
 * v2.1-beta3.0.4 でグラデーションを廃止した。背景は「標準のベタ塗り
 * （widget_bg_image に色フィルターを乗せる）」と「ジャケ写ぼかし（写真を
 * 2枚目の層に敷く）」の2つだけになり、ここが作るのは
 *   - [albumBlur] : ジャケ写を形に切り抜いてぼかした写真
 *   - [glass]     : ミルク・霜の粒・ツヤ・フチ線のガラス層
 * の2種類になった。
 */
object WidgetBackground {

    /**
     * v2.0-beta3: ジャケ写ぼかしの先読み（6サイズ × 2種類）も抱えられるように
     * 少し大きめに持つ。
     */
    private const val CACHE_LIMIT = 40

    /**
     * v3.2-bate3: 枚数ではなく **バイト数** で古いものを追い出す。
     *
     * ぼかしはサイズと解像度で 1枚 100KB〜1MB になり、40枚を数で抱えると
     * 数MB〜数十MB になっていた（低メモリ端末でプレビューや曲送りが重い）。
     * アクセス順の LinkedHashMap にして、合計が上限を超えたら一番古いものから
     * 捨てる。
     */
    private const val CACHE_BYTES_LIMIT = 24 * 1024 * 1024

    /** 480px keeps a 1dp rim sharp after the launcher scales it up. */
    private const val GLASS_WIDTH_PX = 480

    /**
     * v3.3.4 (1-5): ぼかし・ガラスのラスタ幅（px）。設計幅に比例させ、上限 480px。
     *
     * 340dp で 480px（1dp ≒ 1.4px）を保ち、小さいバリアント（1×2 の 170dp など）では
     * そのぶん軽くする（以前は 170dp でも 480px 固定だった）。
     */
    private fun rasterWidthPx(widthDp: Float, maxPx: Int): Int =
        (widthDp.coerceAtLeast(1f) * 1.4f).toInt().coerceIn(96, maxPx)

    private val cache = LinkedHashMap<String, Bitmap>(16, 0.75f, true)
    private var cacheBytes = 0L

    private fun bytesOf(bitmap: Bitmap): Long =
        (bitmap.rowBytes.toLong() * bitmap.height).coerceAtLeast(1L)

    /** 先読みスレッドと本番（メインスレッド）の両方から触るので、ロックして使う。 */
    private fun cacheGet(key: String): Bitmap? = synchronized(cache) { cache[key] }

    private fun cachePut(key: String, bitmap: Bitmap) {
        synchronized(cache) {
            cache.remove(key)?.let { cacheBytes -= bytesOf(it) }
            cache[key] = bitmap
            cacheBytes += bytesOf(bitmap)
            val iterator = cache.entries.iterator()
            while ((cacheBytes > CACHE_BYTES_LIMIT || cache.size > CACHE_LIMIT) &&
                iterator.hasNext()
            ) {
                val eldest = iterator.next()
                cacheBytes -= bytesOf(eldest.value)
                iterator.remove()
            }
        }
    }

    // ---------------------------------------------------------- v1.5 ガラス --

    /**
     * v1.5.1 ガラス: a real glass surface, built in layers on its own ImageView
     * above the base fill:
     *
     *  1. a milky 10% white veil — RemoteViews cannot blur the wallpaper, so the
     *     haze is what stops the surface reading as see-through cellophane,
     *  2. a fine frost grain (3–14/255 white speckle, twice softened), so the
     *     fill looks cloudy at any opacity instead of like flat paint,
     *  3. an ultra-subtle top-to-bottom sheen (light from above, gone by 45%),
     *  4. a specular フチ線: a *white* stroke that fades from a bright top edge
     *     to a faint bottom one, so the rim catches the light like beveled glass.
     *     There is no dark outline at all, even on 白ガラス.
     *
     * Separate from the base so the transparency slider can fade the surface
     * while the rim itself stays crisp — a real glass edge does not vanish when
     * the glass gets thinner.
     *
     * @param darkSurface true when the base is 黒/ジャケ写 (the sheen sits on a
     *        dark body, so the bottom gets a little extra weight)
     * @param rim false hides the border and keeps only the sheen
     */
    /**
     * v3.2-bate6: One UI のシェイプを付けた「白い面」1枚。
     *
     * 標準のときは drawable（widget_bg_card / widget_bg_pill）をそのまま使うが、
     * リーフ・しずく・まるは角ごとに半径が違うので、ここでビットマップに描く。
     * 色は WidgetUpdater が setColorFilter で乗せる（drawable と同じ扱い）。
     */
    fun oneUiSurface(
        widthDp: Float,
        heightDp: Float,
        radiusDp: Float?,
        shape: String
    ): Bitmap {
        val normalized = OneUiShape.normalize(shape)
        val width = (widthDp * 2f).toInt().coerceIn(96, 720)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (heightDp * perDp).toInt().coerceAtLeast(24)
        val key = "s|$widthDp|$heightDp|$radiusDp|$normalized"
        cacheGet(key)?.let { return it }
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val radii = OneUiShape.radiiPx(widthDp, heightDp, radiusDp, normalized, perDp)
        canvas.drawPath(
            OneUiShape.path(width.toFloat(), height.toFloat(), radii),
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        )
        cachePut(key, output)
        return output
    }

    fun glass(
        widthDp: Float,
        heightDp: Float,
        radiusDp: Float?,
        darkSurface: Boolean,
        rim: Boolean,
        /**
         * ミルク（白いヴェール）の色。null で従来の濃さ。ジャケ写ぼかしの
         * 上では写真の彩度を起こすため、薄めの値を渡す（v2.1）。
         */
        milk: Int? = null,
        /** v3.2-bate6: One UI のシェイプ（角ごとの半径）。 */
        shape: String = OneUiShape.STANDARD
    ): Bitmap {
        val milkColor = milk ?: if (darkSurface) 0x1FFFFFFF else 0x1AFFFFFF
        val normalizedShape = OneUiShape.normalize(shape)
        val key = "g|$widthDp|$heightDp|$radiusDp|$darkSurface|$rim|$milkColor|$normalizedShape"
        cacheGet(key)?.let { return it }

        val width = rasterWidthPx(widthDp, GLASS_WIDTH_PX)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (width * (heightDp / widthDp.coerceAtLeast(1f))).toInt().coerceAtLeast(48)
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = (radiusDp?.let { it * perDp } ?: (h / 2f)).coerceAtMost(h / 2f)
        val radii = OneUiShape.radiiPx(widthDp, heightDp, radiusDp, normalizedShape, perDp)

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val shapePath = OneUiShape.path(w, h, radii)
        canvas.clipPath(shapePath)

        // 1. ミルク: a faint white body veil. This is the frosted density that a
        //    plain alpha fill cannot give without a backdrop blur.
        val milkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = milkColor
        }
        canvas.drawRect(0f, 0f, w, h, milkPaint)

        // 2. 霜の粒: fine frost grain, drawn as a repeating soft speckle tile.
        val grain = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(frostGrain(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                .apply {
                    setLocalMatrix(
                        Matrix().apply { setScale(perDp * GRAIN_DP, perDp * GRAIN_DP) }
                    )
                }
        }
        canvas.drawRect(0f, 0f, w, h, grain)

        // 3. ツヤ: a soft highlight from the top edge, gone by 45% of the height.
        val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.45f,
                intArrayOf(0x30FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, sheen)

        // A little more body at the bottom of a dark surface, so the glass has
        // thickness instead of fading out flat.
        if (darkSurface) {
            val bottom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, h, 0f, h * 0.55f,
                    0x14000000,
                    0x00000000,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w, h, bottom)
        }

        if (rim) {
            // 4. フチ線: a specular gradient stroke — bright white at the lit top
            //    edge, fading towards the bottom. Never a dark outline.
            val stroke = (perDp * 1f).coerceAtLeast(1.8f)
            val top = if (darkSurface) 0x59FFFFFF else 0x66FFFFFF
            val bottomRim = if (darkSurface) 0x1AFFFFFF else 0x1FFFFFFF
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                shader = LinearGradient(
                    0f, 0f, 0f, h, top, bottomRim, Shader.TileMode.CLAMP
                )
            }
            val inset = stroke / 2f
            // v3.2-bate6: フチ線も角ごとの半径で描く（しずく・リーフの形が崩れない）。
            val innerRadii = radii.map { (it - inset).coerceAtLeast(0f) }.toFloatArray()
            val innerPath = Path().apply {
                addRoundRect(
                    RectF(inset, inset, w - inset, h - inset),
                    innerRadii, Path.Direction.CW
                )
            }
            canvas.drawPath(innerPath, rimPaint)
        }

        cachePut(key, output)
        return output
    }

    // --------------------------------------------------- v2.0 ジャケ写ぼかし --

    /** Resolution the blurred cover is rasterised at (about 1dp = 1.4px on 340dp).
     *  v3.3.4 (1-5): 上限は 480px のまま、設計幅に比例させる（[rasterWidthPx]）。 */
    private const val BLUR_WIDTH_PX = 480

    /** Cover pixels the blur runs on: tiny on purpose, the upscale does the rest. */
    private const val BLUR_SOURCE_PX = 40

    /** Box-blur radius in source pixels, applied twice (~ a 24–32px Gaussian). */
    private const val BLUR_RADIUS = 7

    /**
     * v3.1-beta5: M3 「ぼかし V1」用の弱めのぼかし。
     *
     * 「ぼかしすぎなので割と細かく見えるくらいにしてほしい」との指定で、
     * 芯を 40 → 96px に細かくし、半径を 7 → 3 に落とした。仕上がりは
     * ジャケ写の形（丸や文字の塊）が分かる程度で、One UI の強いぼかしは
     * 従来のまま。
     */
    internal const val M3_BLUR_SOURCE_PX = 96
    internal const val M3_BLUR_RADIUS = 3

    /**
     * v2.1 彩度: ジャケ写をそのまま敷くと、壁紙の色に負けて「薄い」と見える。
     * 40×40 の芯を作るときに彩度を持ち上げ、コントラストも少しだけ足して、
     * 鮮やかな発色にする。
     *
     * v2.1-beta5: 彩度は設定のスライダー（0..300%）で決まる。倍率は
     * [WidgetPrefs.saturationFactor]（130% = 1.56 で、これまでの 1.55 と同じ）。
     */
    private const val DEFAULT_SATURATION = 1.56f

    private const val CONTRAST = 1.06f

    /**
     * v3.2: 彩度の上限。スライダー 300% は約 6.7 倍になるので、
     * ColorMatrix に渡すときの頭打ちを 4 → 7.2 へ広げた（薄く見えないように）。
     */
    internal const val SATURATION_MAX = 7.2f

    /**
     * ジャケ写ぼかし (v2.0): the now-playing cover as the widget's background.
     *
     * RemoteViews cannot blur anything at runtime, so the whole look is baked
     * into one bitmap here:
     *
     *  1. the cover is reduced to a 40×40 copy (centre-cropped to a square, so a
     *     non-square jacket does not skew),
     *  2. that copy is box-blurred twice — at this size the result is close to a
     *     24–32px Gaussian on the final bitmap,
     *  3. the blurred copy is **centre-cropped** (uniform scale, no stretching)
     *     onto the pill / card shape and clipped to its rounded outline,
     *  4. a light black scrim (v2.1: 18% → the photo keeps its colour) is laid
     *     over it, so the white title and the transport buttons stay legible
     *     over even a bright cover.
     *
     * v2.0-beta2: step 3 used to scale the square non-uniformly onto the wide
     * pill, which squashed the photo. It now fills by the *longer* side and
     * crops the rest, exactly like `CENTER_CROP` — the cover keeps its real
     * proportions and the middle band (top/bottom cropped symmetrically) is what
     * shows.
     *
     * @param fadeBottom true for One UI のグラデーション: adds a soft darkening
     *        towards the bottom edge, still using the photo's own colours
     */
    fun albumBlur(
        widthDp: Float,
        heightDp: Float,
        radiusDp: Float?,
        art: Bitmap,
        scrim: Int = 0x18000000,
        fadeBottom: Boolean = false,
        saturation: Float = DEFAULT_SATURATION,
        /**
         * v3.1-beta5: ぼかしの強さ。M3 の「ぼかし V1」は「ぼかしすぎ」との
         * 声で、ジャケ写のディテールが分かる程度まで弱めた値（[M3_BLUR_SOURCE_PX]
         * / [M3_BLUR_RADIUS]）を渡す。One UI は従来どおりの既定値。
         */
        sourcePx: Int = BLUR_SOURCE_PX,
        radius: Int = BLUR_RADIUS,
        /** v3.2-bate6: One UI のシェイプ（角ごとの半径）。 */
        shape: String = OneUiShape.STANDARD,
        /**
         * v3.3-beta3: ここで形に切り抜くか。false なら全面を塗るだけにして、
         * 呼び出し側（[M3Canvas.surfaceBitmap]）が選んだ枠の形で切り抜く。
         * M3 の「ジャケットぼかし」で、背景（カプセル）と枠（44dp の角丸）が
         * 食い違って四隅に半透明の隙間が出ていた不具合の修正
         * （2026-12-13 の実機スクショ 1000021526）。
         */
        masked: Boolean = true
    ): Bitmap {
        val sat = saturation.coerceIn(0f, SATURATION_MAX)
        val normalizedShape = OneUiShape.normalize(shape)
        val key = "a|${fingerprint(art)}|$widthDp|$heightDp|$radiusDp|$scrim|$fadeBottom|$sat|$sourcePx|$radius|$normalizedShape|$masked"
        cacheGet(key)?.let { return it }

        val width = rasterWidthPx(widthDp, BLUR_WIDTH_PX)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (width * (heightDp / widthDp.coerceAtLeast(1f))).toInt().coerceAtLeast(48)
        val w = width.toFloat()
        val h = height.toFloat()
        val radiusPx = (radiusDp?.let { it * perDp } ?: (h / 2f)).coerceAtMost(h / 2f)
        val radii = OneUiShape.radiiPx(
            widthDp, heightDp, radiusDp, normalizedShape, perDp
        )

        // 1-2. 小さく縮めて2回ぼかした「芯」はジャケ写ごとに1回だけ作る
        //      （v2.0-beta3。サイズごとに作り直していたのをやめた）。
        val blurred = blurBase(art, sat, sourcePx, radius)

        // 3. CENTER_CROP the square onto the shape: one uniform scale for both
        //    axes (no stretching), then centre it and clip to the rounded outline.
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val shape = OneUiShape.path(w, h, radii)
        if (masked) canvas.clipPath(shape)

        val scale = maxOf(w, h) / sourcePx.toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(
                        (w - sourcePx * scale) / 2f,
                        (h - sourcePx * scale) / 2f
                    )
                }
            )
        }
        canvas.drawRect(0f, 0f, w, h, paint)

        // 4. scrim + 明るいジャケ写のときだけ足す薄い幕。
        canvas.drawColor(scrim)
        try {
            val bright = averageLuminance(blurred)
            // v3.2: 彩度を上げた写真の鮮やかさを殺さないよう、白いベールは弱めに。
            val veil = ((bright - 0.58f) * 150f).toInt().coerceIn(0, 56)
            if (veil > 0) canvas.drawColor(veil shl 24)
        } catch (ignored: Throwable) {
            // 平均が取れなくても見た目は成り立つ。
        }
        val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, h * 0.45f, 0f, h,
                0x00000000, 0x12000000,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, shade)

        // 5. One UI のグラデーション: 写真の色のまま、下側だけすっと沈める。
        if (fadeBottom) {
            val fade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    0x00000000, 0x59000000,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w, h, fade)
        }

        cachePut(key, output)
        return output
    }

    // --------------------------------------- v3.2-bate11 One UI 2×2 純正 --

    /**
     * v3.2-bate11: One UI 2×2 の「全面ジャケ写 ＋ 下グラデーション」を1枚にする。
     *
     * 本人確定の案画像（downloads/ideas/mw_oneui_2x2_stock.png）に合わせて、
     *  - ジャケ写をセルいっぱいに CENTER_CROP（角丸・シェイプでクリップ）
     *  - 下側はジャケ写をぼかしたものを、上へ向かって透明に溶かして重ねる
     *  - その上に色ティントのグラデーション（黒 or 白）を重ねて、白文字・
     *    白丸ボタンがどんなジャケ写でも読めるようにする
     *  - ガラスのフチ線を選んでいるときは、同じ角丸で内側にツヤのフチを描く
     *
     * v3.2.1: 幕（ティント）は **下半分（[TintInk.VEIL_FADE_START] = 5割）から**
     * 濃くなる。上半分はジャケ写をくっきり見せ、下へ行くほど [TintInk.veilAlphaAt]
     * のカーブで自然に沈める（ベタ塗りにしない）。
     *
     * 角の外側は透明なので、ウィジェットの形（widget_bg_image）がそのまま見える。
     *
     * @param tint 下の幕の色（0xRRGGBB。不透明度は [tintAlpha] で別に指定）
     * @param tintAlpha 一番下での幕の不透明度（0..255）。0 なら幕もぼかしもなく、
     *                  ジャケ写をそのまま描く（強さ 0%）。
     * @param fadeStart 幕が溶け始める位置（高さの割合、0..1）
     * @param veilArt 下側に、ぼかしたジャケ写を重ねるか（「ジャケット」モードと、
     *                暗い幕のときに重ねる）。
     * @param sourcePx ぼかしの元画像の一辺（px）
     * @param radius ぼかしの半径（px）
     */
    /**
     * v3.2.1（追加レビュー）: 文字色のコントラスト評価用の「幕を乗せる前の下地」。
     *
     * [stockHero] の手順 1・2（ジャケ写の `CENTER_CROP` と、下側へ溶かした
     * ぼかしレイヤー）だけを、評価用の小さいサイズで **同じ関数** を使って描く。
     * ここで作った画素に [TintInk.veilAlphaAt] の幕を重ねれば、実際に描かれる
     * ウィジェットの文字帯とほぼ同じ見た目になり、「ぼかす前の画素で測る」
     * ような厳しすぎる／実際と食い違う評価をしない。
     *
     * 結果は1枚だけ覚えておく（プレビューのスライダーを動かしても作り直さない）。
     */
    @Synchronized
    internal fun stockBackdrop(
        art: Bitmap,
        veilArt: Boolean = true,
        widthPx: Int = BACKDROP_EVAL_WIDTH_PX,
        heightPx: Int = BACKDROP_EVAL_HEIGHT_PX,
        fadeStart: Float = TintInk.VEIL_FADE_START,
        saturation: Float = DEFAULT_SATURATION
    ): Bitmap {
        val sat = saturation.coerceIn(0f, SATURATION_MAX)
        val width = widthPx.coerceIn(8, 512)
        val height = heightPx.coerceIn(8, 512)
        val key = "${fingerprint(art)}|$width|$height|$fadeStart|$sat|$veilArt"
        for (index in backdropKeys.indices) {
            if (backdropKeys[index] == key) backdropValues[index]?.let { return it }
        }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val w = width.toFloat()
        val h = height.toFloat()

        // 1. ジャケ写（くっきり・CENTER_CROP）。
        drawCover(canvas, art, w, h, smooth = true)

        // 2. 下側だけ、ぼかしたジャケ写をグラデーションで溶かして重ねる。
        //    stockHero と同じく blurBase（40×40 の芯）を使い、同じ位置で溶かす。
        if (veilArt) {
            val y0 = h * fadeStart.coerceIn(0f, 0.9f)
            val blurred = blurBase(art, sat, BLUR_SOURCE_PX, BLUR_RADIUS)
            val layer = canvas.saveLayer(0f, 0f, w, h, null)
            drawCover(canvas, blurred, w, h, smooth = true, clipTop = y0)
            val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, y0, 0f, h,
                    0x00FFFFFF, 0xFFFFFFFF.toInt(),
                    Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            canvas.drawRect(0f, y0, w, h, mask)
            canvas.restoreToCount(layer)
        }

        // 2枚だけ覚えておく（ぼかしあり / なし）。
        val slot = if (backdropKeys[0] == null || backdropKeys[0] == key) 0 else 1
        backdropValues[slot] = output
        backdropKeys[slot] = key
        return output
    }

    /** 評価用の下地の大きさ（文字帯を細かく見られる程度。作り直しは軽い）。 */
    internal const val BACKDROP_EVAL_WIDTH_PX = 96
    internal const val BACKDROP_EVAL_HEIGHT_PX = 93

    private val backdropKeys = arrayOfNulls<String>(2)
    private val backdropValues = arrayOfNulls<Bitmap>(2)

    fun stockHero(
        widthDp: Float,
        heightDp: Float,
        radiusDp: Float?,
        shape: String,
        art: Bitmap,
        saturation: Float = DEFAULT_SATURATION,
        tint: Int = 0x000000,
        tintAlpha: Int = 0xE6,
        fadeStart: Float = TintInk.VEIL_FADE_START,
        veilArt: Boolean = true,
        rim: Boolean = false,
        sourcePx: Int = BLUR_SOURCE_PX,
        radius: Int = BLUR_RADIUS
    ): Bitmap {
        val sat = saturation.coerceIn(0f, SATURATION_MAX)
        val normalizedShape = OneUiShape.normalize(shape)
        val key = "h|${fingerprint(art)}|$widthDp|$heightDp|$radiusDp|$normalizedShape|$sat|" +
            "$tint|$tintAlpha|$fadeStart|$veilArt|$rim|$sourcePx|$radius"
        cacheGet(key)?.let { return it }

        // セルの実寸近くで描く（2×2 は 170×165dp。3倍密度でも 510×495px）。
        val width = (widthDp * 3f).toInt().coerceIn(240, 1080)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (heightDp * perDp).toInt().coerceAtLeast(120)
        val w = width.toFloat()
        val h = height.toFloat()

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val radii = OneUiShape.radiiPx(widthDp, heightDp, radiusDp, normalizedShape, perDp)
        val shapePath = OneUiShape.path(w, h, radii)
        canvas.clipPath(shapePath)

        // 1. ジャケ写（くっきり・CENTER_CROP）。
        drawCover(canvas, art, w, h, smooth = false)

        // 2. 下側だけ、ぼかしたジャケ写をグラデーションで溶かして重ねる。
        //    v3.2.1: ぼかすかどうかは呼び出し側（[WidgetUpdater.stockVeil]）が決める。
        //    「ジャケット」モードと暗い幕では重ね、幕が無い（強さ 0%）ときは重ねない。
        val peakAlpha = tintAlpha.coerceIn(0, 255)
        val y0 = h * fadeStart.coerceIn(0f, 0.95f)
        if (veilArt && peakAlpha > 0) {
            val blurred = blurBase(art, sat, sourcePx, radius)
            val layer = canvas.saveLayer(0f, 0f, w, h, null)
            drawCover(canvas, blurred, w, h, smooth = true, clipTop = y0)
            val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, y0, 0f, h,
                    0x00FFFFFF, 0xFFFFFFFF.toInt(),
                    Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            canvas.drawRect(0f, y0, w, h, mask)
            canvas.restoreToCount(layer)
        }

        // 3. 色ティント（下へ行くほど濃い）。
        //
        // v3.2.1: 幕は **下半分（5割）から** 始まり、[TintInk.veilAlphaAt] の
        // カーブ（t^1.7）で下へなめらかに濃くなる。文字色の評価と同じ式を
        // 止め値として並べるので、測ったコントラストと描かれた絵が一致する。
        // 強さ 0%（[tintAlpha] = 0）なら幕を1枚も描かない（ジャケ写そのまま）。
        val base = tint and 0x00FFFFFF
        if (peakAlpha > 0) {
            // 止め値の位置（y0〜h を 0..1 にした値）。カーブを折れ線で近似する。
            // 位置は [TintInk.VEIL_STOPS]（評価と描画で同じ）。
            val steps = TintInk.VEIL_STOPS
            val xs = ArrayList<Float>(steps.size)
            val cs = ArrayList<Int>(steps.size)
            for (step in steps) {
                // セル全体での高さに直して、描画と同じ式で濃さを出す。
                val fraction = fadeStart + step * (1f - fadeStart)
                val alpha = TintInk.veilAlphaAt(fraction, peakAlpha, fadeStart)
                if (xs.isNotEmpty() && step <= xs.last() + 0.0001f) {
                    cs[xs.lastIndex] = base or (alpha shl 24)
                } else {
                    xs += step
                    cs += base or (alpha shl 24)
                }
            }
            val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, y0, 0f, h,
                    cs.toIntArray(),
                    xs.toFloatArray(),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, y0, w, h, tintPaint)
        }

        // 4. ガラスのフチ線（設定で ON のときだけ）。
        if (rim) {
            val stroke = (perDp * 1f).coerceAtLeast(1.8f)
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    0x59FFFFFF, 0x1AFFFFFF,
                    Shader.TileMode.CLAMP
                )
            }
            val inset = stroke / 2f
            val innerRadii = radii.map { (it - inset).coerceAtLeast(0f) }.toFloatArray()
            canvas.drawPath(
                Path().apply {
                    addRoundRect(
                        RectF(inset, inset, w - inset, h - inset),
                        innerRadii, Path.Direction.CW
                    )
                },
                rimPaint
            )
        }

        cachePut(key, output)
        return output
    }

    /** ジャケ写を CENTER_CROP で描く（ぼかしにも使う。[clipTop] より上は描かない）。 */
    private fun drawCover(
        canvas: Canvas,
        art: Bitmap,
        w: Float,
        h: Float,
        smooth: Boolean,
        clipTop: Float = 0f
    ) {
        val sourceW = art.width.coerceAtLeast(1)
        val sourceH = art.height.coerceAtLeast(1)
        val scale = maxOf(w / sourceW, h / sourceH)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(
                        (w - sourceW * scale) / 2f,
                        (h - sourceH * scale) / 2f
                    )
                }
            )
        }
        if (smooth) paint.isFilterBitmap = true
        canvas.drawRect(0f, clipTop, w, h, paint)
    }

    // --------------------------------------------- v2.0-beta3 先読み --
    /** One UI ウィジェットの面の実寸（WidgetUpdater.surfaceSize と同じ値）。 */
    private val PREWARM_SIZES = listOf(
        Triple(162f, 68f, null as Float?),
        Triple(247f, 68f, null as Float?),
        Triple(332f, 68f, null as Float?),
        Triple(162f, 165f, WidgetUpdater.TWO_ROW_RADIUS_DP),
        Triple(247f, 165f, WidgetUpdater.TWO_ROW_RADIUS_DP),
        Triple(332f, 165f, WidgetUpdater.TWO_ROW_RADIUS_DP)
    )

    /** 先読み専用の1本のスレッド（アプリを閉じても残らないデーモン）。 */
    private val prewarmExecutor by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "album-blur-prewarm").apply { isDaemon = true }
        }
    }

    private val prewarmLock = Any()
    private var prewarmKey: String = ""

    /**
     * ジャケ写が変わったら、One UI の各サイズぶんの「ジャケ写ぼかし」を先に
     * 作っておく。本番の描画はキャッシュに当たるだけなので、曲送りの瞬間にも
     * 背景が追いついてくる。失敗しても本番側で同じものを作れるので、無害。
     */
    fun prewarmAlbumBlur(
        art: Bitmap?,
        saturation: Float = DEFAULT_SATURATION,
        sourcePx: Int = BLUR_SOURCE_PX,
        radius: Int = BLUR_RADIUS
    ) {
        if (art == null) return
        val sat = saturation.coerceIn(0f, SATURATION_MAX)
        val key = fingerprint(art) + "|" + sat + "|" + sourcePx + "|" + radius
        synchronized(prewarmLock) {
            if (key == prewarmKey) return
            prewarmKey = key
        }
        prewarmExecutor.execute {
            try {
                for ((width, height, r) in PREWARM_SIZES) {
                    albumBlur(width, height, r, art, saturation = sat, sourcePx = sourcePx, radius = radius)
                    albumBlur(
                        width, height, r, art, fadeBottom = true,
                        saturation = sat, sourcePx = sourcePx, radius = radius
                    )
                }
            } catch (ignored: Throwable) {
                // 先読みが進まなくても、本番で同じものを作れる。
            }
        }
    }

    /**
     * 40×40 に縮めて2回ぼかした「ぼかしの芯」。ジャケ写が変わったときだけ
     * 作り直すので、サイズごとの切り抜きは拡大するだけで済む。
     */
    private var blurBaseSource: Bitmap? = null
    private var blurBaseBitmap: Bitmap? = null
    private var blurBaseSaturation: Float = -1f
    private var blurBaseSourcePx: Int = -1
    private var blurBaseRadius: Int = -1

    @Synchronized
    private fun blurBase(art: Bitmap, saturation: Float, sourcePx: Int, radius: Int): Bitmap {
        blurBaseBitmap?.let {
            if (blurBaseSource === art && blurBaseSaturation == saturation &&
                blurBaseSourcePx == sourcePx && blurBaseRadius == radius
            ) {
                return it
            }
        }

        // a square, centre-cropped, tiny copy of the jacket.
        val side = minOf(art.width, art.height).coerceAtLeast(1)
        val left = (art.width - side) / 2
        val top = (art.height - side) / 2
        val square = Bitmap.createBitmap(art, left, top, side, side)
        val small = Bitmap.createScaledBitmap(square, sourcePx, sourcePx, true)
        if (square !== art) square.recycle()

        val blurred = boxBlurPixels(small, radius, 2)
        small.recycle()
        // v2.1: ぼかすと色が混ざって一段くすむので、芯の段階で彩度を持ち上げる。
        val vivid = vivid(blurred, saturation)
        blurred.recycle()
        blurBaseSource = art
        blurBaseBitmap = vivid
        blurBaseSaturation = saturation
        blurBaseSourcePx = sourcePx
        blurBaseRadius = radius
        return vivid
    }

    /** ビットマップの平均の明るさ（v3.1-beta4: 文字色を選ぶのにも使う）。 */
    internal fun averageLuminance(bitmap: Bitmap): Float {
        var sum = 0f
        var count = 0
        val step = (bitmap.width / 12).coerceAtLeast(1)
        val stepY = (bitmap.height / 8).coerceAtLeast(1)
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = step / 2
            while (x < bitmap.width) {
                sum += AlbumColors.luminance(bitmap.getPixel(x, y))
                count++
                x += step
            }
            y += stepY
        }
        return if (count == 0) 0f else sum / count
    }

    /**
     * 彩度とコントラストを持ち上げた1枚。40×40 なのでコストは無視できる。
     * `ColorMatrix.setSaturation` は輝度を保ったまま色の差を広げるので、
     * 白文字の読みやすさ（明暗の差）はそのままに、色だけ鮮やかになる。
     */
    private fun vivid(source: Bitmap, saturation: Float): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val matrix = ColorMatrix().apply { setSaturation(saturation.coerceIn(0f, SATURATION_MAX)) }
        val shift = (1f - CONTRAST) * 127.5f
        matrix.postConcat(
            ColorMatrix(
                floatArrayOf(
                    CONTRAST, 0f, 0f, 0f, shift,
                    0f, CONTRAST, 0f, 0f, shift,
                    0f, 0f, CONTRAST, 0f, shift,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    /**
     * ジャケ写の内容の指紋（大きさ + 40点の色）。同じ絵が別インスタンスで
     * 届いてもキャッシュを使い回せるようにする。取れない形式では identity に落とす。
     */
    private fun fingerprint(art: Bitmap): String {
        return try {
            val builder = StringBuilder(96)
            builder.append(art.width).append('x').append(art.height).append(':')
            val cols = 8
            val rows = 5
            for (row in 0 until rows) {
                for (col in 0 until cols) {
                    val x = ((col + 0.5f) / cols * art.width).toInt()
                        .coerceIn(0, art.width - 1)
                    val y = ((row + 0.5f) / rows * art.height).toInt()
                        .coerceIn(0, art.height - 1)
                    builder.append(Integer.toHexString(art.getPixel(x, y)))
                }
            }
            builder.toString()
        } catch (e: Throwable) {
            "id:${System.identityHashCode(art)}"
        }
    }

    /**
     * Separable box blur over an ARGB bitmap, repeated [passes] times.
     * Two or three passes of a box blur look like a Gaussian to the eye.
     */
    private fun boxBlurPixels(source: Bitmap, radius: Int, passes: Int): Bitmap {
        val w = source.width
        val h = source.height
        var pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        repeat(passes) {
            // horizontal
            val temp = IntArray(w * h)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var a = 0
                    var r = 0
                    var g = 0
                    var b = 0
                    var n = 0
                    for (dx in -radius..radius) {
                        val sx = (x + dx).coerceIn(0, w - 1)
                        val c = pixels[row + sx]
                        a += (c ushr 24) and 0xFF
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                        n++
                    }
                    temp[row + x] = ((a / n) shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                }
            }
            // vertical
            val out = IntArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var a = 0
                    var r = 0
                    var g = 0
                    var b = 0
                    var n = 0
                    for (dy in -radius..radius) {
                        val sy = (y + dy).coerceIn(0, h - 1)
                        val c = temp[sy * w + x]
                        a += (c ushr 24) and 0xFF
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                        n++
                    }
                    out[y * w + x] = ((a / n) shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                }
            }
            pixels = out
        }

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, w, 0, 0, w, h)
        return result
    }

    // ------------------------------------------------------------- 霜の粒 --

    private const val GRAIN_TILE_PX = 48

    /** One grain pixel is about this many dp across: mist, not sandpaper. */
    private const val GRAIN_DP = 0.8f

    private var grain: Bitmap? = null

    /**
     * A deterministic frost speckle (3–14/255 white), softened twice with a
     * wrap-around 3×3 box blur so the tile repeats without a seam. Drawn through
     * a BitmapShader it reads as fine condensation rather than pixel noise.
     */
    @Synchronized
    private fun frostGrain(): Bitmap {
        // v3.3.3: 描画スレッドが同時に呼んでもタイルを二重に作らないよう同期する。
        grain?.let { return it }
        val n = GRAIN_TILE_PX
        val random = java.util.Random(11_251L)
        var alpha = IntArray(n * n) { 3 + random.nextInt(12) }
        repeat(2) { alpha = blur(alpha, n) }

        val pixels = IntArray(n * n) { (alpha[it] shl 24) or 0x00FFFFFF }
        val tile = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        tile.setPixels(pixels, 0, n, 0, 0, n, n)
        grain = tile
        return tile
    }

    private fun blur(src: IntArray, n: Int): IntArray {
        val out = IntArray(n * n)
        for (y in 0 until n) {
            for (x in 0 until n) {
                var sum = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        sum += src[((y + dy + n) % n) * n + ((x + dx + n) % n)]
                    }
                }
                out[y * n + x] = sum / 9
            }
        }
        return out
    }

    // ------------------------------------- v3.3-beta1 全面ジャケット／形の枠 --//

    /**
     * v3.3-beta1: 「全面ジャケット」の1枚絵。
     *
     * セルいっぱいにジャケット写真を CENTER_CROP し、選んだ
     * [WidgetShapes] の形で切り抜く。角の外側は透明なので、壁紙がそのまま見える。
     * [scrim] が true のとき（曲名 ON）は、下 45% に薄い黒の幕を敷いて、
     * 白文字の曲名が明るい写真の上でも読めるようにする。
     *
     * 写真が無いときは [surface] のベタ面を同じ形で描く（設定が消えない）。
     *
     * v3.3: [fitAll] が true のとき（「枠で切り抜かない（ジャケット全体を表示）」）は、
     * 形による切り抜き（clipPath・角丸）を一切行わず、**元のジャケットを真四角のまま**
     * [fitRect] に fitCenter（欠けずに収める）で描く。横長・縦長のセルでは上下・左右に
     * 透過の余白ができるが、ジャケット画像は欠けない（従来の CENTER_CROP は逆に
     * はみ出した部分を切り落としていた）。
     */
    fun fullCover(
        art: Bitmap?,
        widthDp: Float,
        heightDp: Float,
        shape: String,
        scrim: Boolean,
        surface: Int = 0xFF202124.toInt(),
        fitAll: Boolean = false,
        /**
         * v3.3-beta6: 「少し小さくする（角を尖らせる）」。ON のときは、絵の四隅に
         * [FULL_COVER_CORNER_INSET_DP] の透明な余白を入れる（ランチャーの自動の
         * 角丸クリップで四角の角が丸められないようにする）。
         */
        shrink: Boolean = false
    ): Bitmap {
        val rawWidth = (widthDp * 3f).toInt().coerceIn(240, 1400)
        val rawPerDp = rawWidth / widthDp.coerceAtLeast(1f)
        val rawHeight = (heightDp * rawPerDp).toInt().coerceAtLeast(120)
        // v3.3.4 (1-5): 全面ジャケットも長辺を 640px 以内に抑える（6サイズ分を
        // 同時に受け渡しても重すぎないように。比率・余白の計算は perDp で追従する）。
        val capScale = minOf(
            1f, RemoteWidgetEngine.BACKGROUND_MAX_PX.toFloat() / maxOf(rawWidth, rawHeight)
        )
        val width = (rawWidth * capScale).toInt().coerceAtLeast(64)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (heightDp * perDp).toInt().coerceAtLeast(16)
        val normalized = WidgetShapes.normalize(shape)
        val aspect = artAspect(art)
        val key = "fc|${art?.let { fingerprint(it) } ?: "none"}|$widthDp|$heightDp|" +
            "$normalized|$scrim|$surface|$fitAll|$shrink|$aspect"
        cacheGet(key)?.let { return it }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val w = width.toFloat()
        val h = height.toFloat()
        // v3.3-beta6: 「少し小さくする」は、全部の描画を中心へ少し縮めるだけ。
        // 外側（四隅）は透明のまま残るので、ランチャーの角丸クリップが届かず、
        // 四角の角がそのまま尖って見える。
        val scale = fullCoverScale(w, h, perDp, shrink)
        if (scale < 1f) canvas.scale(scale, scale, w / 2f, h / 2f)
        // v3.3: 枠で切り抜かないときは、形のパスを作らず、ジャケットを
        // fitCenter で収める矩形（[fitRect]）だけを決める。
        val fit = if (fitAll) fitRect(w, h, aspect) else null
        // v3.3-beta2: 形は短辺基準で当てはめる（長方形系は全面、等比の形は
        // 中央の正方形）。以前は形のパスをセルの幅・高さへ引き伸ばしていたため、
        // 横長セルで円が横長の楕円（ラグビーボール型）になっていた。
        val frame = if (fit == null) WidgetShapes.coverFrame(normalized, w, h) else null
        if (frame != null) canvas.clipPath(frame.path)

        if (art != null) {
            if (fit != null) {
                // fitCenter: 元の絵をそのまま（角まで真四角に）欠けずに描く。
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(art, null, fit, paint)
            } else {
                drawCover(canvas, art, w, h, smooth = true)
            }
        } else {
            if (fit != null) {
                canvas.drawRect(fit, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surface })
            } else {
                canvas.drawColor(surface)
            }
        }

        if (scrim) {
            // 幕は曲名の帯の後ろに敷く（形の内側＝またはジャケットの実描画領域に収まる位置）。
            val band = frame?.titleBand ?: fit?.let { titleBandOf(it) } ?: RectF(0f, 0f, w, h)
            /**
             * v3.3-beta6: 幕の高さと濃さを作り直した。
             *
             * 以前は「帯の上端から 15% 上」までしか敷かず、そこから帯の下端へ
             * 一様に濃くなるだけだった。そのため、2行の曲名（とアーティスト名）の
             * 1行目は濃さが 20〜30% ほどしかなく、明るいジャケットでは白文字が
             * 読めなかった。いまは **セルの高さの 52% 相当**まで上へ広げ、上端は
             * 完全な透明から始めて、文字の高さあたりで十分な濃さ（目安 40〜55%）に
             * なるように途中の止め目を置く。下端は写真の下端まで濃いまま。
             */
            val bottom = fit?.bottom?.coerceAtMost(h) ?: h
            val top = (band.bottom - maxOf(band.height(), h * 0.45f)).coerceIn(0f, bottom)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, top, 0f, bottom,
                    intArrayOf(
                        0x00000000, 0x4D000000, 0x8C000000.toInt(),
                        0xB0000000.toInt(), 0xBF000000.toInt()
                    ),
                    floatArrayOf(0f, 0.18f, 0.42f, 0.66f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            // v3.3: 形で切り抜くときは **セルの幅いっぱい** に敷く（clipPath が形の
            // 外を捨てるので、幕の左右にまっすぐな継ぎ目が出ない）。枠で切り抜かない
            // ときだけ、実際に描いたジャケットの幅に合わせる。
            val left = fit?.left ?: 0f
            val right = fit?.right ?: w
            canvas.drawRect(left, top, right, bottom, paint)
        }

        cachePut(key, output)
        return output
    }

    /**
     * v3.3: ジャケットを「欠けずに収める」矩形（fitCenter）。
     *
     * 縦横比 [aspect]（幅 / 高さ）の絵を、セル [width]×[height] の中央に、
     * はみ出さず・切り落とさず置いたときの矩形を返す。ジャケットが無い／
     * 壊れた値のときは正方形（1.0）とみなす。
     */
    internal fun fitRect(width: Float, height: Float, aspect: Float): RectF {
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        val a = if (aspect.isFinite() && aspect > 0f) aspect else 1f
        val destW: Float
        val destH: Float
        if (w / h > a) {
            // セルのほうが横長 → 高さいっぱい、左右に余白。
            destH = h
            destW = h * a
        } else {
            // セルのほうが縦長 → 幅いっぱい、上下に余白。
            destW = w
            destH = w / a
        }
        val left = (w - destW) / 2f
        val top = (h - destH) / 2f
        return RectF(left, top, left + destW, top + destH)
    }

    /** v3.3: ジャケットの縦横比（幅 / 高さ）。無いときは正方形。 */
    internal fun artAspect(art: Bitmap?): Float {
        val aw = art?.width ?: return 1f
        val ah = art?.height ?: return 1f
        return if (aw > 0 && ah > 0) aw.toFloat() / ah.toFloat() else 1f
    }

    /** v3.3: fitCenter で描いたジャケットの、下 52% の帯（幕と曲名の位置）。 */
    private fun titleBandOf(fit: RectF): RectF {
        val side = minOf(fit.width(), fit.height())
        /**
         * v3.3-beta6: 0.30 → 0.52。2行の曲名＋アーティスト名が入っても、幕が
         * 文字の上端まで届く高さにする（[fullCover] の幕はこの帯の下端を基準に
         * セルの高さの 52% まで塗る）。
         */
        val bandH = side * 0.52f
        return RectF(fit.left, fit.bottom - bandH, fit.right, fit.bottom)
    }

    /**
     * v3.3-beta6: 全面ジャケットを「少し小さくする」ための倍率。
     *
     * 四隅に [FULL_COVER_CORNER_INSET_DP] の透明な余白が残るように、セルの
     * 中心を固定して縮める。幅と高さで必要な倍率が違うので、**小さいほう**を
     * 使う（どちらの辺でも余白が 5.5dp を下回らない）。
     */
    internal fun fullCoverScale(
        width: Float,
        height: Float,
        /** 1dp あたりの画素数（dp で渡すときは 1f）。 */
        perDp: Float = 1f,
        shrink: Boolean
    ): Float {
        if (!shrink) return 1f
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        // v3.3-beta6: 余白は dp。ビットマップは px なので、必ず perDp を掛ける
        // （掛け忘れると 5.5px しか空かず、実寸の 1/3 しか余白ができない）。
        val inset = FULL_COVER_CORNER_INSET_DP * perDp.coerceAtLeast(0.01f)
        return minOf((w - inset * 2f) / w, (h - inset * 2f) / h).coerceIn(0.5f, 1f)
    }

    /** v3.3-beta6: 「少し小さくする」で四隅に残す透明な余白（dp）。 */
    const val FULL_COVER_CORNER_INSET_DP = 5.5f

    /**
     * v3.3-beta2: 全面ジャケットの曲名を置く余白（dp）。
     *
     * 形の内側に収まる帯（[WidgetShapes.coverFrame] の `titleBand`）から、
     * TextView に付ける左右・下の余白を求める。曲名は中央寄せで置く。
     *
     * v3.3: [fitAll]（枠で切り抜かない）のときは、形の帯ではなく **実際に
     * 描いたジャケットの矩形**（[fitRect]）の内側に置く。横長・縦長のセルでは
     * 左右・上下に透過の余白があるので、その分を余白として戻す。
     */
    fun fullCoverTitleInsetDp(
        widthDp: Float,
        heightDp: Float,
        shape: String,
        fitAll: Boolean = false,
        artAspect: Float = 1f,
        /** v3.3-beta6: 「少し小さくする」ON（縮んだあとの絵に合わせて余白を広げる）。 */
        shrink: Boolean = false
    ): FullCoverTitleInset {
        val w = widthDp.coerceAtLeast(1f)
        val h = heightDp.coerceAtLeast(1f)
        val base = if (fitAll) {
            val fit = fitRect(w, h, artAspect)
            // ジャケットの短辺の 4% を内側へ（ジャケットの縁に文字を付けない）。
            val pad = minOf(fit.width(), fit.height()) * 0.04f
            FullCoverTitleInset(
                left = (fit.left + pad).coerceIn(0f, w / 2f),
                right = (w - fit.right + pad).coerceIn(0f, w / 2f),
                bottom = (h - fit.bottom).coerceIn(0f, h)
            )
        } else {
            val frame = WidgetShapes.coverFrame(shape, w, h)
            val band = frame.titleBand
            // 帯の端ちょうどで折り返すと1文字ぶん足りず「…」だけになることがあるので、
            // 短辺の 4% だけ外へ広げる（形の内側に残る範囲）。
            val side = minOf(w, h)
            val slack = side * 0.04f
            FullCoverTitleInset(
                left = (band.left - slack).coerceIn(0f, w / 2f),
                right = (w - band.right - slack).coerceIn(0f, w / 2f),
                bottom = (h - band.bottom).coerceIn(0f, h)
            )
        }
        if (!shrink) return base
        /**
         * v3.3-beta6: 絵を中心へ縮めた分、余白を広げる。
         *
         * 縮小で絵の左端・右端・下端は中心へ寄るので、元の余白に「寄った量」を
         * 足せば、文字は縮めたあとの絵の内側にちょうど収まる。
         */
        val scale = fullCoverScale(w, h, 1f, shrink = true)
        val padX = (w - w * scale) / 2f
        val padY = (h - h * scale) / 2f
        return FullCoverTitleInset(
            left = base.left * scale + padX,
            right = base.right * scale + padX,
            bottom = base.bottom * scale + padY
        )
    }

    /** 全面ジャケットの曲名の余白（dp）。 */
    data class FullCoverTitleInset(val left: Float, val right: Float, val bottom: Float)

    /**
     * v3.3-beta1: ウィジェットの枠（コンテナ）を [WidgetShapes] の形で描いた
     * 白い面。drawable と同じく、色は WidgetUpdater が setColorFilter で乗せる。
     */
    fun containerSurface(widthDp: Float, heightDp: Float, shape: String): Bitmap {
        val normalized = WidgetShapes.normalize(shape)
        val width = (widthDp * 2f).toInt().coerceIn(96, 900)
        val perDp = width / widthDp.coerceAtLeast(1f)
        val height = (heightDp * perDp).toInt().coerceAtLeast(24)
        val key = "cs|$widthDp|$heightDp|$normalized"
        cacheGet(key)?.let { return it }
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        // v3.3-beta3: 背景の枠は、ジャケットぼかしなどの面（M3Canvas）と
        // 同じ [WidgetShapes.framePath] で描く。横長のセルで円を引き伸ばして
        // 楕円にしない（2026-12-13 の実機スクショ 1000021534）。
        canvas.drawPath(
            WidgetShapes.framePath(
                normalized,
                RectF(0f, 0f, width.toFloat(), height.toFloat())
            ),
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        )
        cachePut(key, output)
        return output
    }
}
