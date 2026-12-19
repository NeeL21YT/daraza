package com.daraza.app.core

import com.daraza.app.core.navigation.DarazaDestination
import com.daraza.app.core.navigation.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutesTest {
    @Test fun `builders fill the path templates`() {
        assertEquals("borrower/b1", Routes.borrower("b1"))
        assertEquals("borrower/b1/edit", Routes.borrowerEdit("b1"))
        assertEquals("loan/l1", Routes.loan("l1"))
        assertEquals("loan/l1/repayments", Routes.repayments("l1"))
        assertEquals("loan/l1/ledger", Routes.ledger("l1"))
        assertEquals("loan/l1/edit", Routes.editLoan("l1"))
        assertEquals("loan/l1/rate", Routes.changeRate("l1"))
    }
    @Test fun `create loan optionally carries the borrower`() {
        assertEquals("create-loan", Routes.createLoan())
        assertEquals("create-loan?borrowerId=b1", Routes.createLoan("b1"))
    }
    @Test fun `repay route carries settle and replace only when needed`() {
        assertEquals("loan/l1/repay", Routes.repay("l1"))
        assertEquals("loan/l1/repay?settle=true", Routes.repay("l1", settle = true))
        assertEquals("loan/l1/repay?replace=r9", Routes.repay("l1", replaceRepaymentId = "r9"))
        assertEquals("loan/l1/repay?settle=true&replace=r9", Routes.repay("l1", settle = true, replaceRepaymentId = "r9"))
    }
    @Test fun `templates contain every argument the builders produce`() {
        listOf(Routes.BORROWER, Routes.BORROWER_EDIT).forEach { assertTrue(it.contains("{${Routes.ARG_BORROWER_ID}}")) }
        listOf(Routes.LOAN, Routes.LOAN_REPAY, Routes.LOAN_REPAYMENTS, Routes.LOAN_LEDGER, Routes.LOAN_EDIT, Routes.LOAN_RATE).forEach { assertTrue(it.contains("{${Routes.ARG_LOAN_ID}}")) }
        assertTrue(Routes.LOAN_REPAY.contains("{${Routes.ARG_SETTLE}}") && Routes.LOAN_REPAY.contains("{${Routes.ARG_REPLACE}}"))
    }
    @Test fun `every screen route is distinct and cannot collide with a tab`() {
        val all = listOf(Routes.ADD_BORROWER, Routes.BORROWER, Routes.BORROWER_EDIT, Routes.CREATE_LOAN, Routes.PICK_LOAN, Routes.LOAN, Routes.LOAN_REPAY,
            Routes.LOAN_REPAYMENTS, Routes.LOAN_LEDGER, Routes.LOAN_EDIT, Routes.LOAN_RATE) + DarazaDestination.topLevel.map { it.route }
        assertEquals(all.size, all.toSet().size)
    }
    @Test fun `literal screens cannot be mistaken for ids`() {
        // "create-loan" / "add-borrower" / "pick-loan" must not match the "loan/{id}" or "borrower/{id}" patterns.
        listOf(Routes.ADD_BORROWER, Routes.PICK_LOAN, "create-loan").forEach { assertFalse(it.startsWith("loan/") || it.startsWith("borrower/")) }
    }
    @Test fun `only the four tabs show the tab bar`() {
        DarazaDestination.topLevel.forEach { assertTrue(Routes.isTopLevel(it.route)) }
        listOf(Routes.LOAN, Routes.ADD_BORROWER, Routes.PICK_LOAN, null, "").forEach { assertFalse(Routes.isTopLevel(it)) }
    }
}
