package com.example.airemote

/** Pure read-only UI formatter; no strategy, equity, or control inputs. */
internal object ObservedTableFactsText {
    fun render(hole: List<String>?, board: List<String>?, pot: Long?,
               heroTurnConfirmed: Boolean, fresh: Boolean): String {
        fun cards(list: List<String>?): String =
            list?.takeIf { it.isNotEmpty() }?.joinToString(" ",transform=VisibleCardOverlayText::readable) ?: "—"
        val amount = pot?.takeIf { it >= 0 }?.let {
            "${it/100}.${(it%100).toString().padStart(2,'0')}"
        } ?: "—"
        if (!fresh) return "HERO: — · Борд: —\nБанк: — · Ход: —\nЖдём свежий кадр"
        return "HERO: ${cards(hole)} · Борд: ${cards(board)}\n" +
            "Банк: $amount · Ход: " + (if (heroTurnConfirmed) "HERO" else "не подтверждён") +
            "\nДанные текущего кадра"
    }
}
