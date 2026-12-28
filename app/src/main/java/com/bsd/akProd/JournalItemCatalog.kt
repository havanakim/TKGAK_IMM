package com.bsd.akProd

import android.content.res.AssetManager
import java.math.BigDecimal

internal object JournalItemCatalog {
    data class Item(
        val category: String, val detail: String, val spec: String, val cavity: String,
        val standardCt: BigDecimal?, val standardWeight: BigDecimal, val insertWeight: BigDecimal,
        /** 제품코드 (품번), the 7th column of cpvc-item-specs.tsv; blank when not given. */
        val code: String = ""
    )

    /**
     * 제품코드 (품번) of a journal's 품목 ("분류 / 품목" or just "품목") and 규격, from cpvc-item-specs.tsv alone
     * (no DB), for journals written before the code was kept. Blank when the pair is not in the catalog.
     */
    fun codeFor(assets: AssetManager, item: String, spec: String): String = column(assets, item, spec, 6)

    /** 캐비티수 of a journal's 품목 and 규격 from the same file; blank when the pair is not in it. */
    fun cavityFor(assets: AssetManager, item: String, spec: String): String = column(assets, item, spec, 2)

    private fun column(assets: AssetManager, item: String, spec: String, index: Int): String =
        if (item.isBlank() || spec.isBlank()) "" else runCatching {
            assets.open("cpvc-item-specs.tsv").bufferedReader(Charsets.UTF_8).useLines { column(it, item, spec, index) }
        }.getOrDefault("")

    /** Column [index] of the first of [rows] for [item] ("분류 / 품목" or just "품목") and [spec]; blank without one. */
    fun column(rows: Sequence<String>, item: String, spec: String, index: Int): String {
        val detail = item.substringAfter(" / ").trim()
        return rows.filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('\t') }
            .firstOrNull { it.size > index && it[0].trim() == detail && it[1].trim() == spec.trim() }
            ?.get(index)?.trim().orEmpty()
    }

    fun load(assets: AssetManager): List<Item> {
        val standards = assets.open("cpvc-item-specs.tsv").bufferedReader(Charsets.UTF_8).useLines { rows ->
            rows.filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('\t') }
                .filter { it.size >= 6 }.associateBy { it[0].trim() to it[1].trim() }
        }
        return DBHelper.getConnection().use { connection ->
            connection.prepareStatement("""
                SELECT DISTINCT LTRIM(RTRIM(Category1)) AS category,
                       LTRIM(RTRIM(Category2)) AS detail, LTRIM(RTRIM(Spec)) AS spec
                FROM dbo.TB_ITEM_MST
                WHERE IsActive = 1 AND Category1 IS NOT NULL AND Category2 IS NOT NULL AND Spec IS NOT NULL
                ORDER BY category, detail, spec
            """.trimIndent()).use { statement ->
                statement.queryTimeout = 15
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            val category = rows.getString(1)
                            val detail = rows.getString(2)
                            val spec = rows.getString(3)
                            val standard = standards[detail to spec] ?: continue
                            if (category.isBlank()) continue
                            add(Item(category, detail, spec, standard[2], standard[3].toBigDecimalOrNull(),
                                standard[4].toBigDecimalOrNull() ?: BigDecimal.ZERO,
                                standard[5].toBigDecimalOrNull() ?: BigDecimal.ZERO,
                                standard.getOrNull(6)?.trim().orEmpty()))
                        }
                    }
                }
            }
        }
    }
}
