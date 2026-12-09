-- Preview first in the intended database. Set @Apply = 1 to commit the listed changes.
-- SQL Server with JSON support and database compatibility level 130+.
SET NOCOUNT ON;

DECLARE @Apply bit = 0;
DECLARE @IncludePbTemperatures bit = 0; -- NH/H1–H4 can come from either a photo or manual input.

IF @Apply = 1 AND @@TRANCOUNT <> 0
BEGIN
    RAISERROR ('Run apply mode outside an existing transaction.', 16, 1);
    RETURN;
END;

DROP TABLE IF EXISTS #PcRoundDocuments, #PcRoundChanges;

DECLARE @Stages TABLE (Stage int PRIMARY KEY);
INSERT INTO @Stages VALUES (1),(2),(3),(4),(5);

DECLARE @Keys TABLE (FieldKey nvarchar(40) COLLATE Latin1_General_100_BIN2 PRIMARY KEY);
INSERT INTO @Keys
SELECT CONCAT(p.Prefix, s.Stage)
FROM @Stages s
CROSS JOIN (VALUES (N'IF'),(N'IP'),(N'IV'),(N'IT'),(N'HP'),(N'HT'),
                   (N'S'),(N'RV'),(N'BP'),(N'RP')) p(Prefix);

INSERT INTO @Keys
VALUES (N'IF0'),(N'S0'),(N'MBP1'),(N'MBP2'),(N'MBP3'),(N'MR1'),(N'MR2'),(N'MR3'),
       (N'MRS'),(N'MS6'),(N'MS5'),(N'MS0'),(N'MSB'),
       (N'SUCKBACK_1_PRESSURE'),(N'SUCKBACK_1_SPEED'),(N'SUCKBACK_1_POSITION'),
       (N'SUCKBACK_1_BACK_PRESSURE');

INSERT INTO @Keys
SELECT CONCAT(p.Prefix, N'_', s.Stage, N'_', m.Measurement)
FROM @Stages s
CROSS JOIN (VALUES (N'INJECT'),(N'HOLD'),(N'METER')) p(Prefix)
CROSS JOIN (VALUES (N'PRESSURE'),(N'SPEED'),(N'POSITION'),(N'TIME'),(N'BACK_PRESSURE')) m(Measurement)
WHERE (p.Prefix <> N'HOLD' OR s.Stage <= 3)
  AND (m.Measurement <> N'TIME' OR p.Prefix <> N'METER')
  AND (m.Measurement <> N'BACK_PRESSURE' OR p.Prefix = N'METER');

CREATE TABLE #PcRoundDocuments (
    RequestId bigint NOT NULL,
    JsonColumn char(5) NOT NULL,
    OriginalJson nvarchar(max) NOT NULL,
    UpdatedJson nvarchar(max) NOT NULL,
    PRIMARY KEY (RequestId, JsonColumn)
);

INSERT INTO #PcRoundDocuments
SELECT t.REQUEST_ID, j.JsonColumn, j.Document, j.Document
FROM dbo.TB_PC_CONDITION t
CROSS APPLY (VALUES ('JSON1', t.JSON1), ('JSON2', t.JSON2)) j(JsonColumn, Document)
WHERE ISJSON(j.Document) = 1;

CREATE TABLE #PcRoundChanges (
    RequestId bigint NOT NULL,
    JsonColumn char(5) NOT NULL,
    FieldKey nvarchar(40) COLLATE Latin1_General_100_BIN2 NOT NULL,
    BeforeValue nvarchar(max) NOT NULL,
    BeforeType int NOT NULL,
    AfterValue nvarchar(40) NOT NULL,
    PRIMARY KEY (RequestId, JsonColumn, FieldKey)
);

INSERT INTO #PcRoundChanges
SELECT d.RequestId, d.JsonColumn, f.[key], f.[value], f.[type], rounded.Value
FROM #PcRoundDocuments d
CROSS APPLY OPENJSON(d.OriginalJson, N'$.FIELDS') f
CROSS APPLY (VALUES (REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
    f.[value], N' ', N''), NCHAR(9), N''), NCHAR(10), N''), NCHAR(13), N''), N'O', N'0'), N'o', N'0'))) n(Value)
CROSS APPLY (VALUES (CASE WHEN LEFT(n.Value, 1) IN (N'+', N'-')
    THEN SUBSTRING(n.Value, 2, LEN(n.Value)) ELSE n.Value END)) unsigned(Value)
CROSS APPLY (VALUES (CONVERT(nvarchar(40),
    TRY_CONVERT(decimal(38,1), TRY_CONVERT(decimal(38,18), LEFT(n.Value, 40)))))) rounded(Value)
WHERE f.[type] IN (1, 2)
  AND (EXISTS (SELECT 1 FROM @Keys k WHERE k.FieldKey = f.[key] COLLATE Latin1_General_100_BIN2
                 AND DATALENGTH(k.FieldKey) = DATALENGTH(f.[key]))
       OR (@IncludePbTemperatures = 1 AND d.JsonColumn = 'JSON1'
           AND JSON_VALUE(d.OriginalJson, N'$.HMI') COLLATE Latin1_General_100_BIN2 = N'P'
           AND f.[key] COLLATE Latin1_General_100_BIN2 IN (N'NH',N'H1',N'H2',N'H3',N'H4')
           AND DATALENGTH(f.[key]) = 4))
  AND unsigned.Value COLLATE Latin1_General_100_BIN2 LIKE N'%[0-9]%'
  AND unsigned.Value COLLATE Latin1_General_100_BIN2 NOT LIKE N'%[^0-9.]%'
  AND LEN(n.Value) <= 40
  AND (CHARINDEX(N'.', unsigned.Value) = 0 OR LEN(unsigned.Value) - CHARINDEX(N'.', unsigned.Value) <= 18)
  AND rounded.Value IS NOT NULL
  AND (f.[type] = 2 OR CONVERT(varbinary(max), f.[value]) <> CONVERT(varbinary(max), rounded.Value));

SELECT RequestId AS REQUEST_ID, JsonColumn AS JSON_COLUMN, FieldKey AS FIELD_KEY,
       BeforeValue AS BEFORE_VALUE, BeforeType AS BEFORE_JSON_TYPE, AfterValue AS AFTER_VALUE
FROM #PcRoundChanges
ORDER BY RequestId, JsonColumn, FieldKey;

IF @Apply = 0
    RETURN;

-- Refuse ambiguous JSON paths such as duplicate FIELDS members or duplicate target keys.
IF EXISTS (
    SELECT 1
    FROM #PcRoundDocuments d
    JOIN #PcRoundChanges c ON c.RequestId = d.RequestId AND c.JsonColumn = d.JsonColumn
    WHERE (SELECT COUNT(*) FROM OPENJSON(d.OriginalJson) f
           WHERE f.[key] = N'FIELDS' AND DATALENGTH(f.[key]) = 12) <> 1
       OR (SELECT COUNT(*) FROM OPENJSON(d.OriginalJson, N'$.FIELDS') f
           WHERE f.[key] COLLATE Latin1_General_100_BIN2 = c.FieldKey
             AND DATALENGTH(f.[key]) = DATALENGTH(c.FieldKey)) <> 1
)
    THROW 50001, 'Duplicate FIELDS or measurement key. No rows updated.', 1;

DECLARE @RequestId bigint, @JsonColumn char(5), @Key nvarchar(40), @Value nvarchar(40), @Sql nvarchar(max);
DECLARE changes CURSOR LOCAL FAST_FORWARD FOR
    SELECT RequestId, JsonColumn, FieldKey, AfterValue FROM #PcRoundChanges;
OPEN changes;
FETCH NEXT FROM changes INTO @RequestId, @JsonColumn, @Key, @Value;
WHILE @@FETCH_STATUS = 0
BEGIN
    -- Some SQL Server versions require a path literal. Only the allowlisted key goes into it.
    SET @Sql = N'UPDATE #PcRoundDocuments SET UpdatedJson = JSON_MODIFY(UpdatedJson, '
        + QUOTENAME(CONCAT(N'strict $.FIELDS."', @Key, N'"'), N'''')
        + N', @Value) WHERE RequestId = @RequestId AND JsonColumn = @JsonColumn;';
    EXEC sys.sp_executesql @Sql, N'@RequestId bigint, @JsonColumn char(5), @Value nvarchar(40)',
        @RequestId, @JsonColumn, @Value;
    FETCH NEXT FROM changes INTO @RequestId, @JsonColumn, @Key, @Value;
END;
CLOSE changes;
DEALLOCATE changes;

DELETE FROM #PcRoundDocuments
WHERE CONVERT(varbinary(max), OriginalJson) = CONVERT(varbinary(max), UpdatedJson);

DECLARE @Json1Updated int, @Json2Updated int;
SET XACT_ABORT ON;
BEGIN TRY
    BEGIN TRANSACTION;

    UPDATE t SET JSON1 = d.UpdatedJson
    FROM dbo.TB_PC_CONDITION t
    JOIN #PcRoundDocuments d ON d.RequestId = t.REQUEST_ID AND d.JsonColumn = 'JSON1'
    WHERE CONVERT(varbinary(max), t.JSON1) = CONVERT(varbinary(max), d.OriginalJson);
    SET @Json1Updated = @@ROWCOUNT;

    UPDATE t SET JSON2 = d.UpdatedJson
    FROM dbo.TB_PC_CONDITION t
    JOIN #PcRoundDocuments d ON d.RequestId = t.REQUEST_ID AND d.JsonColumn = 'JSON2'
    WHERE CONVERT(varbinary(max), t.JSON2) = CONVERT(varbinary(max), d.OriginalJson);
    SET @Json2Updated = @@ROWCOUNT;

    IF @Json1Updated + @Json2Updated <> (SELECT COUNT(*) FROM #PcRoundDocuments)
        THROW 50002, 'Source JSON changed during preview. All updates rolled back. Rerun the script.', 1;

    COMMIT TRANSACTION;
    SELECT @Json1Updated AS JSON1_UPDATED, @Json2Updated AS JSON2_UPDATED;
END TRY
BEGIN CATCH
    IF XACT_STATE() <> 0 ROLLBACK TRANSACTION;
    THROW;
END CATCH;
