package com.example.airemote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinancialSurfaceTest {
    @Test fun blocksCashier() {
        assertEquals(FinancialSurface.CASHIER, FinancialSurface.detect("Касса"))
        assertEquals(FinancialSurface.CASHIER, FinancialSurface.detect("example:id/cashier_title"))
    }

    @Test fun blocksDeposit() {
        assertEquals(FinancialSurface.DEPOSIT, FinancialSurface.detect("Пополнение баланса"))
        assertEquals(FinancialSurface.DEPOSIT, FinancialSurface.detect("Top-up"))
        assertNull(FinancialSurface.detect("Пополнить стек"))
    }

    @Test fun blocksPayment() {
        assertEquals(FinancialSurface.PAYMENT, FinancialSurface.detect("Платёжные данные"))
        assertEquals(FinancialSurface.PAYMENT, FinancialSurface.detect("Card number"))
        assertNull(FinancialSurface.detect("Банк"))
    }
}
