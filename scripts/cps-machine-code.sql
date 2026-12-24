-- CP 사출기 호기 코드 C01~C16 → CPS01~CPS16 (MES 설비 코드와 같은 체계). PB 호기는 pbs-machine-code.sql(웹: CPVC_DEVICE_CODE_PBS.sql)로 바꿉니다.
-- 대상: TB_PC_CONDITION, AKPROD_CPVC_JOURNAL, TB_CPVC_INJECTION_LOG 의 호기 컬럼과 JSON 안의 호기.
-- LETTCCMMNDETAILCODE 의 C01~C06 은 클레임 코드(CLM004)이므로 대상이 아닙니다.
-- 앱 1.3.62 이상, CPS 코드를 쓰는 AKEP 웹과 함께 적용합니다. 여러 번 실행해도 됩니다: 이전 버전 앱이 나중에 올린
-- C 코드가 있으면 다시 실행하세요. 수정시각(UPDATED_AT)은 바꾸지 않습니다.
SET XACT_ABORT ON;
SET LOCK_TIMEOUT 10000;
BEGIN TRY
    BEGIN TRANSACTION;

    DECLARE @code TABLE (old varchar(3) PRIMARY KEY, new varchar(5) NOT NULL);
    INSERT INTO @code
    SELECT 'C' + n, 'CPS' + n
    FROM (VALUES ('01'),('02'),('03'),('04'),('05'),('06'),('07'),('08'),
                 ('09'),('10'),('11'),('12'),('13'),('14'),('15'),('16')) v(n);

    IF COL_LENGTH(N'dbo.TB_CPVC_INJECTION_LOG', N'DEVICE_CODE') < 5
    BEGIN
        -- 컬럼 길이를 바꾸려면 그 컬럼을 쓰는 제약과 인덱스를 잠시 내려야 합니다.
        ALTER TABLE dbo.TB_CPVC_INJECTION_LOG DROP CONSTRAINT CK_CPVC_INJECTION_DEVICE;
        DROP INDEX IX_CPVC_INJECTION_LOOKUP ON dbo.TB_CPVC_INJECTION_LOG;
        ALTER TABLE dbo.TB_CPVC_INJECTION_LOG ALTER COLUMN DEVICE_CODE varchar(5) NOT NULL;
        CREATE INDEX IX_CPVC_INJECTION_LOOKUP
            ON dbo.TB_CPVC_INJECTION_LOG (WORK_DATE, DEVICE_CODE, SHIFT_NO, LOG_ID DESC);
    END;

    DECLARE @pc int, @journal int, @log int;

    UPDATE t SET DEVICE_CODE = c.new,
        JSON1 = REPLACE(t.JSON1, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"'),
        JSON2 = REPLACE(t.JSON2, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"')
    FROM dbo.TB_PC_CONDITION t JOIN @code c ON LTRIM(RTRIM(t.DEVICE_CODE)) = c.old;
    SET @pc = @@ROWCOUNT;

    UPDATE t SET MACHINE_NO = c.new,
        FORM_JSON = REPLACE(t.FORM_JSON, N'"machine":"' + c.old + N'"', N'"machine":"' + c.new + N'"')
    FROM dbo.AKPROD_CPVC_JOURNAL t JOIN @code c ON LTRIM(RTRIM(t.MACHINE_NO)) = c.old;
    SET @journal = @@ROWCOUNT;

    UPDATE t SET DEVICE_CODE = c.new,
        JSON1 = REPLACE(t.JSON1, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"'),
        JSON2 = REPLACE(t.JSON2, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"'),
        SOURCE_JSON1 = REPLACE(t.SOURCE_JSON1, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"'),
        SOURCE_JSON2 = REPLACE(t.SOURCE_JSON2, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"')
    FROM dbo.TB_CPVC_INJECTION_LOG t JOIN @code c ON t.DEVICE_CODE = c.old;
    SET @log = @@ROWCOUNT;

    IF OBJECT_ID(N'dbo.CK_CPVC_INJECTION_DEVICE', N'C') IS NULL
        ALTER TABLE dbo.TB_CPVC_INJECTION_LOG WITH CHECK ADD CONSTRAINT CK_CPVC_INJECTION_DEVICE CHECK (DEVICE_CODE IN (
            'CPS01','CPS02','CPS03','CPS04','CPS05','CPS06','CPS07','CPS08',
            'CPS09','CPS10','CPS11','CPS12','CPS13','CPS14','CPS15','CPS16'));

    -- 컬럼이나 JSON에 이전 코드가 하나라도 남으면 전부 취소합니다.
    IF EXISTS (SELECT 1 FROM dbo.TB_PC_CONDITION t JOIN @code c ON c.old IN (
            LTRIM(RTRIM(t.DEVICE_CODE)), JSON_VALUE(t.JSON1, '$.MACHINE'), JSON_VALUE(t.JSON2, '$.MACHINE')))
       OR EXISTS (SELECT 1 FROM dbo.AKPROD_CPVC_JOURNAL t JOIN @code c ON c.old IN (
            LTRIM(RTRIM(t.MACHINE_NO)), JSON_VALUE(t.FORM_JSON, '$.machine')))
       OR EXISTS (SELECT 1 FROM dbo.TB_CPVC_INJECTION_LOG t JOIN @code c ON c.old IN (
            t.DEVICE_CODE, JSON_VALUE(t.JSON1, '$.MACHINE'), JSON_VALUE(t.JSON2, '$.MACHINE'),
            JSON_VALUE(t.SOURCE_JSON1, '$.MACHINE'), JSON_VALUE(t.SOURCE_JSON2, '$.MACHINE')))
        THROW 50001, N'이전 호기 코드가 남아 있습니다. 변경 없이 취소합니다.', 1;

    COMMIT TRANSACTION;
    SELECT @pc AS TB_PC_CONDITION, @journal AS AKPROD_CPVC_JOURNAL, @log AS TB_CPVC_INJECTION_LOG;
END TRY
BEGIN CATCH
    IF @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
    THROW;
END CATCH;
