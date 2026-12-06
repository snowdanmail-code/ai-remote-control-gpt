package com.example.airemote

internal enum class FinancialSurface {
    CASHIER, DEPOSIT, PAYMENT;

    companion object {
        private val cashier = Regex("""(?iu)\b(?:касса|кассу|cashier|withdraw(?:al)?)\b""")
        private val deposit = Regex("""(?iu)\b(?:пополнить(?:\s+(?:сч[её]т|баланс))?|пополнение|deposit|top[ -]?up)\b""")
        private val payment = Regex("""(?iu)\b(?:плат[её]ж\w*|оплат\w*|payment\w*|pay now|cvv|cvc|card number|номер карты)\b""")

        fun detect(label: CharSequence): FinancialSurface? {
            val text = label.toString().replace('_', ' ')
            if (text.contains("пополнить стек", ignoreCase = true) &&
                deposit.findAll(text).count() == 1 &&
                !cashier.containsMatchIn(text) && !payment.containsMatchIn(text)) return null
            return when {
                payment.containsMatchIn(text) -> PAYMENT
                deposit.containsMatchIn(text) -> DEPOSIT
                cashier.containsMatchIn(text) -> CASHIER
                else -> null
            }
        }
    }
}
