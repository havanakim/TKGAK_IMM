package com.bsd.akProd

import org.json.JSONObject

internal object JournalPreviousValues {
    private val aliases = mapOf(
        "injection" to "CT_INJECT", "cooling" to "CT_COOL", "gauge" to "HOLD_GAUGE",
        "front" to "WATER_TEMP", "rear" to "WATER_TEMP_REAR", "meterTime" to "METER_TIME",
        "hopper" to "HOPPER_DRYER", "residence" to "ROBOT_DWELL", "cushion" to "REMAIN_DIST",
        "humidity" to "HUMIDITY", "oil" to "OIL_TEMP", "material" to "MATERIAL", "ambient" to "ROOM_TEMP"
    )

    fun fromAkep(machine: String, date: String, item: String, spec: String, requestId: String): JSONObject? =
        DBHelper.getConnection().use { connection ->
            connection.prepareStatement("""
                SELECT TOP (1) CONVERT(char(10), l.WORK_DATE, 23),
                       JSON_QUERY(CASE WHEN ISJSON(l.JSON1) = 1 THEN l.JSON1 END, '$.CPVC_ENTRY')
                FROM dbo.TB_CPVC_INJECTION_LOG l
                LEFT JOIN dbo.TB_ITEM_MST i ON i.FittingId = l.FITTING_ID
                WHERE l.DEVICE_CODE = ? AND l.WORK_DATE <= CONVERT(date, ?, 23)
                  AND (NULLIF(?, '') IS NULL OR ISNULL(l.REQUEST_ID, '') <> ?)
                  AND (l.ITEM_LABEL = ? OR
                      (LTRIM(RTRIM(i.Spec)) = ? AND
                       CONCAT(LTRIM(RTRIM(i.Category1)), N' / ', LTRIM(RTRIM(i.Category2))) = ?))
                  AND JSON_QUERY(CASE WHEN ISJSON(l.JSON1) = 1 THEN l.JSON1 END, '$.CPVC_ENTRY') IS NOT NULL
                ORDER BY l.WORK_DATE DESC, l.LOG_ID DESC
            """.trimIndent()).use { statement ->
                statement.queryTimeout = 15
                statement.setString(1, machine)
                statement.setString(2, date)
                statement.setString(3, requestId)
                statement.setString(4, requestId)
                statement.setString(5, "$item / $spec")
                statement.setString(6, spec)
                statement.setString(7, item)
                statement.executeQuery().use result@{ rows ->
                    if (!rows.next()) return@result null
                    val workDate = rows.getString(1)
                    val saved = JSONObject(rows.getString(2))
                    val values = JSONObject()
                    for (key in saved.keys()) {
                        if (saved.isNull(key)) continue
                        values.put(aliases[key] ?: JournalMeasurementKeys.formKey(key), saved.get(key))
                    }
                    JSONObject().put("date", workDate).put("time", saved.optString("workTime"))
                        .put("cycle", saved.optString("cycle")).put("measurements", values)
                }
            }
        }
}
