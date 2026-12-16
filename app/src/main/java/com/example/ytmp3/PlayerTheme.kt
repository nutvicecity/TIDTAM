package com.example.ytmp3

import android.content.Context
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity

/** Looks of the player screen. [METAL] is the original skin; [EMBER] and [INDUSTRIAL] follow the Skill-by-Toe themes. */
class PlayerTheme(
    val id: String, val name: String,
    val rootTop: Int, val rootBottom: Int,
    val bannerTop: Int, val bannerBottom: Int, val bannerText: Int,
    val bezelTop: Int, val bezelBottom: Int, val bezelStroke: Int, val bezelRadius: Int,
    val labelTop: Int, val labelBottom: Int, val labelText: Int, val labelTab: Int, val labelTabText: Int, val labelRadius: Int,
    val screenRim: Int, val screenRadius: Int,
    val trackTop: Int, val trackBottom: Int, val fillTop: Int, val fillBottom: Int, val thumbTop: Int, val thumbBottom: Int,
    val btnTop: Int, val btnBottom: Int, val btnRim: Int, val btnTint: Int,
    val playFilled: Boolean, val playTop: Int, val playBottom: Int, val playInner: Int, val playIcon: Int,
    val dockTop: Int, val dockBottom: Int,
    val chipFill: Int, val chipText: Int,
    val title: Int, val meta: Int, val timeTotal: Int, val accent: Int,
    val panelTop: Int, val panelBottom: Int,
) {
    companion object {
        val METAL = PlayerTheme(
            "metal", "โลหะ ส้ม",
            0xFF343A42.toInt(), 0xFF181B20.toInt(),
            0xFF383E46.toInt(), 0xFF2B3037.toInt(), 0xFFA4ADB7.toInt(),
            0xFF3A4048.toInt(), 0xFF20252A.toInt(), 0xFF14171A.toInt(), 14,
            0xFFF4EFE0.toInt(), 0xFFE0D9C2.toInt(), 0xFF1D3A8A.toInt(), 0xFFB7AD84.toInt(), 0xFF222222.toInt(), 3,
            0xFF4A525B.toInt(), 7,
            0xFF0C0E10.toInt(), 0xFF1D2126.toInt(), 0xFFFF9A1F.toInt(), 0xFFC76400.toInt(), 0xFFFFBB55.toInt(), 0xFFB45F00.toInt(),
            0xFF50575F.toInt(), 0xFF23272C.toInt(), 0xFF14171A.toInt(), 0xFFAEB7C0.toInt(),
            false, 0xFFFFA533.toInt(), 0xFFC76400.toInt(), 0xFF14171A.toInt(), 0xFFFF9A1F.toInt(),
            0xFF30363D.toInt(), 0xFF1C2025.toInt(),
            0xFF14171A.toInt(), 0xFF8D96A0.toInt(),
            0xFFFF9A1F.toInt(), 0xFF9AA3AC.toInt(), 0xFF8D96A0.toInt(), 0xFFFF9A1F.toInt(),
            0xFF2A3036.toInt(), 0xFF181B20.toInt(),
        )

        /** Skill "ember-dashboard": charcoal surfaces, one ember-orange accent, 20 px rounded cards, hairline borders. */
        val EMBER = PlayerTheme(
            "ember", "Ember",
            0xFF0E0F10.toInt(), 0xFF0E0F10.toInt(),
            0xFF1C1E20.toInt(), 0xFF1C1E20.toInt(), 0xFFA1A3A7.toInt(),
            0xFF1C1E20.toInt(), 0xFF1C1E20.toInt(), 0x14FFFFFF, 20,
            0xFF26282A.toInt(), 0xFF26282A.toInt(), 0xFFF4F4F5.toInt(), 0xFFF46232.toInt(), 0xFFFFFFFF.toInt(), 12,
            0x1AFFFFFF, 14,
            0xFF26282A.toInt(), 0xFF26282A.toInt(), 0xFFFF7A45.toInt(), 0xFFD9481B.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD2C0.toInt(),
            0xFF26282A.toInt(), 0xFF26282A.toInt(), 0x14FFFFFF, 0xFFA1A3A7.toInt(),
            true, 0xFFFF7A45.toInt(), 0xFFD9481B.toInt(), 0xFFF46232.toInt(), 0xFFFFFFFF.toInt(),
            0xFF1C1E20.toInt(), 0xFF1C1E20.toInt(),
            0xFF26282A.toInt(), 0xFFA1A3A7.toInt(),
            0xFFF4F4F5.toInt(), 0xFFA1A3A7.toInt(), 0xFF6E7175.toInt(), 0xFFF46232.toInt(),
            0xFF1C1E20.toInt(), 0xFF0E0F10.toInt(),
        )

        /** Skill "industrial-3d": brushed-metal grey, graphite readouts, raised keys, one signal orange. */
        val INDUSTRIAL = PlayerTheme(
            "industrial", "Industrial 3D",
            0xFFF0F2F4.toInt(), 0xFFE3E6EA.toInt(),
            0xFF43474E.toInt(), 0xFF17191C.toInt(), 0xFFD5D9DE.toInt(),
            0xFFFDFDFD.toInt(), 0xFFC4C9CF.toInt(), 0xFF9EA4AB.toInt(), 20,
            0xFFFFFFFF.toInt(), 0xFFF3F4F6.toInt(), 0xFF1C1F23.toInt(), 0xFFC6CACF.toInt(), 0xFF1C1F23.toInt(), 10,
            0xFF17191C.toInt(), 15,
            0xFFB9BEC4.toInt(), 0xFFD3D7DC.toInt(), 0xFFF26B1D.toInt(), 0xFFFF9A4D.toInt(), 0xFFF6F7F8.toInt(), 0xFFC6CACF.toInt(),
            0xFFF6F7F8.toInt(), 0xFFC6CACF.toInt(), 0x33000000, 0xFF24282D.toInt(),
            true, 0xFFF57A2E.toInt(), 0xFFC24206.toInt(), 0xFFF26B1D.toInt(), 0xFFFFFFFF.toInt(),
            0xFFF8F9FA.toInt(), 0xFFD5D9DE.toInt(),
            0xFFC6CACF.toInt(), 0xFF24282D.toInt(),
            0xFFB84A07.toInt(), 0xFF4B5259.toInt(), 0xFF4B5259.toInt(), 0xFFB84A07.toInt(),
            0xFF2B2F35.toInt(), 0xFF17191C.toInt(),
        )

        val all = listOf(METAL, EMBER, INDUSTRIAL)
        private const val PREFS = "player_theme"

        fun current(c: Context): PlayerTheme {
            val id = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("id", METAL.id)
            return all.firstOrNull { it.id == id } ?: METAL
        }

        fun save(c: Context, t: PlayerTheme) { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("id", t.id).apply() }
    }

    // ---- drawable builders (all in code so the whole look can be swapped at runtime) ----

    private fun grad(top: Int, bottom: Int, radiusDp: Int = 0, shape: Int = GradientDrawable.RECTANGLE, strokeColor: Int = 0, strokeDp: Int = 0) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            this.shape = shape
            if (shape == GradientDrawable.RECTANGLE) cornerRadius = radiusDp.dp.toFloat()
            if (strokeDp > 0) setStroke(strokeDp.dp, strokeColor)
        }

    fun root(): Drawable = grad(rootTop, rootBottom)
    fun banner(): Drawable = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(bannerTop, bannerBottom))
    fun bezel(): Drawable = grad(bezelTop, bezelBottom, bezelRadius, strokeColor = bezelStroke, strokeDp = 2)
    fun label(): Drawable = grad(labelTop, labelBottom, labelRadius)
    fun labelTabBg(): Drawable = GradientDrawable().apply {
        setColor(labelTab)
        val r = labelRadius.dp.toFloat()
        cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
    }
    fun screen(): Drawable = LayerDrawable(arrayOf(grad(screenRim, screenRim, screenRadius), grad(0xFF000000.toInt(), 0xFF000000.toInt(), screenRadius - 1))).apply {
        setLayerInset(1, 2.dp, 2.dp, 2.dp, 2.dp)
    }
    fun roundBtn(): Drawable = LayerDrawable(arrayOf(
        grad(btnRim, btnRim, shape = GradientDrawable.OVAL),
        grad(btnTop, btnBottom, shape = GradientDrawable.OVAL),
    )).apply { setLayerInset(1, 2.dp, 2.dp, 2.dp, 2.dp) }
    fun play(): Drawable =
        if (playFilled) grad(playTop, playBottom, shape = GradientDrawable.OVAL)
        else LayerDrawable(arrayOf(
            grad(playTop, playBottom, shape = GradientDrawable.OVAL),
            grad(0xFF0B0D0F.toInt(), 0xFF0B0D0F.toInt(), shape = GradientDrawable.OVAL),
            grad(0xFF343A41.toInt(), playInner, shape = GradientDrawable.OVAL),
        )).apply { setLayerInset(1, 4.dp, 4.dp, 4.dp, 4.dp); setLayerInset(2, 8.dp, 8.dp, 8.dp, 8.dp) }
    fun dock(): Drawable = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(dockTop, dockBottom)).apply {
        val r = 26.dp.toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }
    fun chip(): Drawable = grad(chipFill, chipFill, 14)
    fun seekTrack(): Drawable {
        val bg = grad(trackTop, trackBottom, 6).apply { setSize(-1, 12.dp) }
        val fill = ClipDrawable(grad(fillTop, fillBottom, 6).apply { setSize(-1, 12.dp) }, Gravity.START, ClipDrawable.HORIZONTAL)
        return LayerDrawable(arrayOf(bg, fill)).apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
    }
    fun thumb(): Drawable = grad(thumbTop, thumbBottom, shape = GradientDrawable.OVAL, strokeColor = 0x55000000, strokeDp = 1).apply { setSize(22.dp, 22.dp) }
    fun panel(): Drawable = grad(panelTop, panelBottom)
    fun themeChip(selected: Boolean): Drawable =
        grad(btnTop, btnBottom, 14, strokeColor = if (selected) accent else btnRim, strokeDp = if (selected) 3 else 1)
}
