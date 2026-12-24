package com.bsd.akProd

import org.json.JSONObject
import java.sql.Connection
import java.sql.Timestamp

/**
 * CPVC 공정일지 on the server, dbo.[TABLE] (scripts/cpvc-journal-schema.sql): every 사번's journals, so the 조회 list
 * shows all of them. Only the registrant's uploads change a row. Every call returns null / false while the table
 * is missing, so the app keeps working from the tablet until the script is applied.
 */
internal object JournalServer {
    const val TABLE = "AKPROD_CPVC_JOURNAL"
    /** Rows one 조회 returns at most (the newest first). */
    const val LIMIT = 300

    fun available(c: Connection): Boolean = c.createStatement().use { s ->
        s.queryTimeout = 10
        s.executeQuery("SELECT OBJECT_ID(N'dbo.$TABLE',N'U')").use { r -> r.next() && r.getObject(1) != null }
    }

    /** Journals of every 사번 for 생산일자 [date] ([ProductionDay]; blank: all days) and [machine] (blank: all), newest first; null without the table. */
    fun search(date: String, machine: String): List<InjectionJournalStore.Entry>? =
        DBHelper.openConnection().use { c ->
            if (!available(c)) return null
            c.prepareStatement("""
                SELECT TOP ($LIMIT) JOURNAL_UID, USER_ID, SOURCE, FORM_JSON FROM dbo.$TABLE
                WHERE DELETED = 0 AND (? = '' OR CONVERT(date, NULLIF(?, ''), 23) =
                    CASE WHEN TRY_CONVERT(time, NULLIF(LTRIM(RTRIM(JSON_VALUE(FORM_JSON, '$.time'))), N'')) < '08:00'
                         THEN DATEADD(DAY, -1, WORK_DATE) ELSE WORK_DATE END)
                  AND (? = '' OR MACHINE_NO = ?)
                ORDER BY WORK_DATE DESC, UPDATED_AT DESC
            """.trimIndent()).use { s ->
                s.queryTimeout = 20
                s.setString(1, date); s.setString(2, date); s.setString(3, machine); s.setString(4, machine)
                s.executeQuery().use { r ->
                    buildList {
                        while (r.next()) add(InjectionJournalStore.Entry(
                            0, r.getString(3), JSONObject(r.getString(4)), r.getString(2).trim(), r.getString(1).trim()
                        ))
                    }
                }
            }
        }

    /** The registrant's journal for a capture [source], saved from any tablet; null when none or without the table. */
    fun fromSource(owner: String, source: String): InjectionJournalStore.Entry? =
        DBHelper.openConnection().use { c ->
            if (!available(c)) return null
            c.prepareStatement(
                "SELECT TOP (1) JOURNAL_UID, FORM_JSON FROM dbo.$TABLE WHERE USER_ID = ? AND SOURCE = ? AND DELETED = 0 ORDER BY UPDATED_AT DESC"
            ).use { s ->
                s.queryTimeout = 15; s.setString(1, owner); s.setString(2, source)
                s.executeQuery().use { r ->
                    if (r.next()) InjectionJournalStore.Entry(0, source, JSONObject(r.getString(2)), owner, r.getString(1).trim())
                    else null
                }
            }
        }

    /** The latest journal, any 사번's, that is an 이전값 for [query]; null when none or without the table. */
    fun previous(query: JournalPreviousLookup.Query): JSONObject? = DBHelper.openConnection().use { c ->
        if (!available(c)) return null
        c.prepareStatement("""
            SELECT TOP (1) j.FORM_JSON FROM dbo.$TABLE j
            CROSS APPLY (SELECT ISNULL(TRY_CONVERT(time, NULLIF(LTRIM(RTRIM(JSON_VALUE(j.FORM_JSON, '$.time'))), N'')), '00:00') AS WORK_TIME) t
            WHERE j.DELETED = 0 AND j.MACHINE_NO = ? AND j.JOURNAL_UID <> ?
              AND (j.WORK_DATE < CONVERT(date, ?, 23) OR (j.WORK_DATE = CONVERT(date, ?, 23) AND t.WORK_TIME <= CONVERT(time, ?)))
              AND LTRIM(RTRIM(JSON_VALUE(j.FORM_JSON, '$.item'))) = ? AND LTRIM(RTRIM(JSON_VALUE(j.FORM_JSON, '$.spec'))) = ?
            ORDER BY j.WORK_DATE DESC, t.WORK_TIME DESC, j.UPDATED_AT DESC
        """.trimIndent()).use { s ->
            s.queryTimeout = 15
            s.setString(1, query.machine); s.setString(2, query.uid)
            s.setString(3, query.date); s.setString(4, query.date)
            s.setString(5, JournalPreviousLookup.clockOr(query.time, "23:59"))
            s.setString(6, query.item.trim()); s.setString(7, query.spec.trim())
            s.executeQuery().use { r -> if (r.next()) JSONObject(r.getString(1)) else null }
        }
    }

    /** Capture ids the registrant has journals for on the server (any tablet); empty without the table. */
    fun registeredCaptureIds(owner: String): Set<String> = DBHelper.openConnection().use { c ->
        if (!available(c)) return emptySet()
        c.prepareStatement("SELECT SOURCE FROM dbo.$TABLE WHERE USER_ID = ? AND SOURCE IS NOT NULL AND DELETED = 0").use { s ->
            s.queryTimeout = 15; s.setString(1, owner)
            s.executeQuery().use { r -> buildSet { while (r.next()) add(r.getString(1).trim().substringBefore(':')) } }
        }
    }

    /**
     * Writes [upload] on [c]: inserts it, or updates the row of the same uid when it belongs to the same 사번 and is
     * not newer. A row of another 사번 or a newer one is left as it is (the upload is done either way).
     */
    /**
     * 제품코드 (품번) for PRODUCT_CD (scripts/cpvc-journal-product-cd.sql); null when no 품목 was chosen from the catalog.
     * An update never blanks a code already there (filled by scripts/cpvc-journal-product-cd-backfill.sql for older
     * journals whose tablet copy has none).
     */
    private fun productCode(form: org.json.JSONObject) = form.optString("productCode").trim().ifBlank { null }

    fun write(c: Connection, upload: InjectionJournalStore.Upload) {
        val e = upload.entry
        val form = e.form
        val at = Timestamp(upload.updatedAt)
        val updated = c.prepareStatement("""
            UPDATE dbo.$TABLE SET WRITER_NAME = ?, WORK_DATE = CONVERT(date, ?, 23), MACHINE_NO = ?, SHIFT = ?,
                SOURCE = ?, FORM_JSON = ?, DELETED = ?, UPDATED_AT = ?, SYNCED_AT = SYSDATETIME(),
                PRODUCT_CD = COALESCE(?, PRODUCT_CD)
            WHERE JOURNAL_UID = ? AND USER_ID = ? AND UPDATED_AT <= ?
        """.trimIndent()).use { s ->
            s.queryTimeout = 20
            s.setString(1, form.optString("writerName").ifBlank { null })
            s.setString(2, form.getString("date")); s.setString(3, form.getString("machine"))
            s.setString(4, form.optString("shift").ifBlank { null }); s.setString(5, e.source)
            s.setString(6, form.toString()); s.setBoolean(7, upload.deleted); s.setTimestamp(8, at)
            s.setString(9, productCode(form))
            s.setString(10, e.uid); s.setString(11, e.owner); s.setTimestamp(12, at)
            s.executeUpdate()
        }
        if (updated > 0) return
        c.prepareStatement("""
            INSERT INTO dbo.$TABLE (JOURNAL_UID, USER_ID, WRITER_NAME, WORK_DATE, MACHINE_NO, SHIFT, SOURCE, FORM_JSON, DELETED, UPDATED_AT, PRODUCT_CD)
            SELECT ?, ?, ?, CONVERT(date, ?, 23), ?, ?, ?, ?, ?, ?, ?
            WHERE NOT EXISTS (SELECT 1 FROM dbo.$TABLE WITH (UPDLOCK, HOLDLOCK) WHERE JOURNAL_UID = ?)
        """.trimIndent()).use { s ->
            s.queryTimeout = 20
            s.setString(1, e.uid); s.setString(2, e.owner); s.setString(3, form.optString("writerName").ifBlank { null })
            s.setString(4, form.getString("date")); s.setString(5, form.getString("machine"))
            s.setString(6, form.optString("shift").ifBlank { null }); s.setString(7, e.source)
            s.setString(8, form.toString()); s.setBoolean(9, upload.deleted); s.setTimestamp(10, at)
            s.setString(11, productCode(form)); s.setString(12, e.uid)
            s.executeUpdate()
        }
    }
}
