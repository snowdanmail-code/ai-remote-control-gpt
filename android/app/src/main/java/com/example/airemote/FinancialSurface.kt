package com.example.airemote

internal enum class FinancialSurface {
    CASHIER, DEPOSIT, PAYMENT;

    companion object {
        private val cashier = Regex("""(?iu)(?<![\p{L}\p{N}])(?:касса|кассу|cashier|withdraw(?:al)?)(?![\p{L}\p{N}])""")
        private val deposit = Regex("""(?iu)(?<![\p{L}\p{N}])(?:пополнить(?:\s+(?:сч[её]т|баланс))?|пополнение|deposit|top[ -]?up)(?![\p{L}\p{N}])""")
        private val payment = Regex("""(?iu)(?<![\p{L}\p{N}])(?:плат[её]ж\p{L}*|оплат\p{L}*|payment\p{L}*|pay now|cvv|cvc|card number|номер карты)(?![\p{L}\p{N}])""")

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
