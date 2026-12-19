package com.example.audiobook

/** Сопоставление позиции в аудио и позиции в тексте: линейно между точками синхронизации. */
object Sync {
    fun msToChar(ms: Long, anchors: List<Anchor>, totalMs: Long, textLen: Int): Int {
        val pts = (listOf(0.0 to 0.0) + anchors.map { it.ms.toDouble() to it.charOffset.toDouble() } +
            (totalMs.toDouble() to textLen.toDouble())).sortedBy { it.first }
        return interp(ms.toDouble(), pts).toInt()
    }

    fun charToMs(ch: Int, anchors: List<Anchor>, totalMs: Long, textLen: Int): Long {
        val pts = (listOf(0.0 to 0.0) + anchors.map { it.charOffset.toDouble() to it.ms.toDouble() } +
            (textLen.toDouble() to totalMs.toDouble())).sortedBy { it.first }
        return interp(ch.toDouble(), pts).toLong()
    }

    private fun interp(x: Double, p: List<Pair<Double, Double>>): Double {
        if (p.size < 2) return 0.0
        if (x <= p.first().first) return p.first().second
        for (i in 1 until p.size) {
            val (x1, y1) = p[i]
            if (x <= x1) {
                val (x0, y0) = p[i - 1]
                return if (x1 == x0) y1 else y0 + (y1 - y0) * (x - x0) / (x1 - x0)
            }
        }
        return p.last().second
    }
}
