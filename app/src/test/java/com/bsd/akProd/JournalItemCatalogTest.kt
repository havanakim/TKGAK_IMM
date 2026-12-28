package com.bsd.akProd

import org.junit.Assert.assertEquals
import org.junit.Test

class JournalItemCatalogTest {
    private val rows = listOf("# 품목\t규격\t캐비티", "", "엘보\t25mm(신)\t4\t34.6\t99.49\t\tCODE-A", "엘보\t32mm\t2\t33.7\t168.4")

    private fun column(item: String, spec: String, index: Int) =
        JournalItemCatalog.column(rows.asSequence(), item, spec, index)

    @Test
    fun findsCavityAndCodeByItemAndSpec() {
        assertEquals("4", column("엘보류 / 엘보", "25mm(신)", 2))
        assertEquals("2", column("엘보", " 32mm ", 2))
        assertEquals("CODE-A", column("엘보류 / 엘보", "25mm(신)", 6))
    }

    @Test
    fun blankWhenMissing() {
        assertEquals("", column("엘보", "99mm", 2))
        assertEquals("", column("티", "32mm", 2))
        // This row has no 제품코드 column.
        assertEquals("", column("엘보", "32mm", 6))
    }
}
