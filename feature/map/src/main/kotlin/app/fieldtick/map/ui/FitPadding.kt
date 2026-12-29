package app.fieldtick.map.ui

/** Camera padding in pixels, per edge. */
data class FitPadding(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        /** Share of each axis that must stay free for the fitted bounds, however large the requested padding is. */
        const val MIN_FREE_FRACTION = 0.4f

        /**
         * [wanted] padding scaled down so that at least [MIN_FREE_FRACTION] of the [widthPx] x [heightPx] view remains. A small
         * map (the 200 dp trim preview) with padding made for a full-screen one would otherwise leave no room at all, and
         * MapLibre then frames the bounds at a meaningless zoom instead of the route.
         */
        fun clampTo(wanted: FitPadding, widthPx: Int, heightPx: Int): FitPadding {
            fun axis(a: Int, b: Int, size: Int): Pair<Int, Int> {
                val room = (size * (1f - MIN_FREE_FRACTION)).toInt().coerceAtLeast(0)
                val lo = a.coerceAtLeast(0)
                val hi = b.coerceAtLeast(0)
                val sum = lo + hi
                if (sum <= room) return lo to hi
                val k = room.toFloat() / sum
                return (lo * k).toInt() to (hi * k).toInt()
            }
            val (l, r) = axis(wanted.left, wanted.right, widthPx)
            val (t, b) = axis(wanted.top, wanted.bottom, heightPx)
            return FitPadding(l, t, r, b)
        }
    }
}
