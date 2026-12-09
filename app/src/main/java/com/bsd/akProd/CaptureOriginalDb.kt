package com.bsd.akProd

import java.io.File
import java.security.MessageDigest
import java.sql.Connection
import java.util.UUID

/**
 * Original HMI photos in dbo.[TABLE] (scripts/pc-condition-photo-schema.sql), keyed by the capture's
 * ORIGINAL_IMAGE_ID (UUID) and the photo number. One capture's photos are written in one transaction.
 *
 * jTDS stalls when a large binary is sent as one parameter, so each photo goes as 64KB hex literals appended
 * with IMAGE.WRITE. Before commit, the stored length and SHA-256 are compared with the file.
 */
internal object CaptureOriginalDb {
    const val TABLE = "TB_PC_CONDITION_PHOTO"
    private const val CHUNK = 64 * 1024
    const val MAX_BYTES = 30_000_000L

    fun uuid(id: String): String? = runCatching { UUID.fromString(id).toString() }.getOrNull()?.takeIf { it == id }

    /** True if the table exists in the configured DB, so the app keeps working before the script is applied. */
    fun available(c: Connection): Boolean = c.createStatement().use { s ->
        s.queryTimeout = 10
        s.executeQuery("SELECT OBJECT_ID(N'dbo.$TABLE',N'U')").use { r -> r.next() && r.getObject(1) != null }
    }

    /** Number of stored photos for each of [ids]; ids with none are left out. */
    fun counts(ids: Collection<String>): Map<String, Int> {
        val valid = ids.mapNotNull(::uuid).distinct()
        if (valid.isEmpty()) return emptyMap()
        return DBHelper.openConnection().use { c ->
            if (!available(c)) return emptyMap()
            valid.chunked(200).flatMap { part ->
                c.prepareStatement(
                    "SELECT IMAGE_ID, COUNT(*) FROM [dbo].[$TABLE] WHERE IMAGE_ID IN (${part.joinToString(",") { "?" }}) GROUP BY IMAGE_ID"
                ).use { s ->
                    s.queryTimeout = 15
                    part.forEachIndexed { i, id -> s.setString(i + 1, id) }
                    s.executeQuery().use { r ->
                        buildList { while (r.next()) add(r.getString(1).trim() to r.getInt(2)) }
                    }
                }
            }.toMap()
        }
    }

    /**
     * Stores [files] as photos 1..n of [id]. Does nothing if the DB already holds photos for [id].
     * Returns false when the photo table is missing.
     */
    fun upload(id: String, user: String, files: List<File>, progress: (String) -> Unit = {}): Boolean {
        val key = requireNotNull(uuid(id)) { "원본 사진 번호를 확인하세요." }
        require(files.isNotEmpty() && files.size <= 10) { "원본 사진은 1~10장이어야 합니다." }
        files.forEach { require(it.length() in 1..MAX_BYTES) { "원본 사진 크기를 확인하세요: ${it.length()} bytes" } }
        DBHelper.openConnection().use { c ->
            if (!available(c)) return false
            c.autoCommit = false
            try {
                c.createStatement().use { s ->
                    s.queryTimeout = 10
                    s.execute("SET LOCK_TIMEOUT 10000"); s.execute("SET XACT_ABORT ON")
                }
                val existing = c.prepareStatement(
                    "SELECT COUNT(*) FROM [dbo].[$TABLE] WITH (UPDLOCK,HOLDLOCK) WHERE IMAGE_ID=?"
                ).use { s ->
                    s.queryTimeout = 15; s.setString(1, key)
                    s.executeQuery().use { r -> r.next(); r.getInt(1) }
                }
                if (existing > 0) { c.rollback(); return true }
                files.forEachIndexed { index, file ->
                    val seq = index + 1
                    val bytes = file.readBytes()
                    val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                    c.prepareStatement(
                        "INSERT INTO [dbo].[$TABLE] (IMAGE_ID,SEQ,USER_ID,BYTES,SHA256,IMAGE) VALUES (?,?,?,?,?,0x)"
                    ).use { s ->
                        s.queryTimeout = 15
                        s.setString(1, key); s.setInt(2, seq); s.setString(3, user)
                        s.setInt(4, bytes.size); s.setBytes(5, sha)
                        check(s.executeUpdate() == 1) { "원본 사진 등록 건수를 확인하세요." }
                    }
                    c.createStatement().use { s ->
                        s.queryTimeout = 30
                        var offset = 0
                        while (offset < bytes.size) {
                            val end = minOf(offset + CHUNK, bytes.size)
                            progress("원본 사진 $seq/${files.size} 전송 ${end / 1024}/${bytes.size / 1024}KB")
                            // key is a validated UUID and seq an Int, so the literals cannot break the statement.
                            s.executeUpdate(
                                "UPDATE [dbo].[$TABLE] SET IMAGE.WRITE(0x${hex(bytes, offset, end)},NULL,NULL) " +
                                    "WHERE IMAGE_ID='$key' AND SEQ=$seq"
                            )
                            offset = end
                        }
                    }
                    c.prepareStatement(
                        "SELECT DATALENGTH(IMAGE), CASE WHEN HASHBYTES('SHA2_256',IMAGE)=SHA256 THEN 1 ELSE 0 END " +
                            "FROM [dbo].[$TABLE] WHERE IMAGE_ID=? AND SEQ=?"
                    ).use { s ->
                        s.queryTimeout = 30; s.setString(1, key); s.setInt(2, seq)
                        s.executeQuery().use { r ->
                            check(r.next() && r.getLong(1) == bytes.size.toLong() && r.getInt(2) == 1) {
                                "원본 사진 $seq 저장 확인에 실패했습니다."
                            }
                        }
                    }
                }
                c.commit()
                CaptureDbLog.write("original photos uploaded id=$key count=${files.size}")
                return true
            } catch (e: Throwable) {
                runCatching { c.rollback() }; throw e
            }
        }
    }

    /** Writes the stored photos of [id] into [directory] as 1.image, 2.image… Returns how many were written. */
    fun download(id: String, directory: File): Int {
        val key = requireNotNull(uuid(id)) { "원본 사진 번호를 확인하세요." }
        return DBHelper.openConnection().use { c ->
            if (!available(c)) return 0
            c.prepareStatement("SELECT SEQ, BYTES, SHA256, IMAGE FROM [dbo].[$TABLE] WHERE IMAGE_ID=? ORDER BY SEQ").use { s ->
                s.queryTimeout = 60; s.setString(1, key)
                s.executeQuery().use { r ->
                    var count = 0
                    while (r.next()) {
                        val file = File(directory, "${r.getInt(1)}.image")
                        val bytes = r.getLong(2); val sha = r.getBytes(3)
                        val digest = MessageDigest.getInstance("SHA-256")
                        r.getBinaryStream(4).use { input ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(CHUNK)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    digest.update(buffer, 0, read); output.write(buffer, 0, read)
                                }
                            }
                        }
                        check(file.length() == bytes && digest.digest().contentEquals(sha)) { "원본 사진 ${r.getInt(1)}이 손상됐습니다." }
                        count++
                    }
                    count
                }
            }
        }
    }

    private val digits = "0123456789ABCDEF".toCharArray()
    private fun hex(bytes: ByteArray, from: Int, to: Int): String {
        val out = CharArray((to - from) * 2)
        for (i in from until to) {
            val v = bytes[i].toInt() and 0xFF
            out[(i - from) * 2] = digits[v ushr 4]; out[(i - from) * 2 + 1] = digits[v and 0x0F]
        }
        return String(out)
    }
}
