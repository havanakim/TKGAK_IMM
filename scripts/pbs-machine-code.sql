-- PB 사출기 호기 코드 P01~P12 → PBS01~PBS12 (MES 설비 코드와 같은 체계).
-- 대상: TB_PC_CONDITION, AKPROD_CPVC_JOURNAL 의 호기 컬럼과 JSON 안의 호기. JSON의 "HMI":"P" 는 화면 종류라 그대로 둡니다.
-- 앱 1.3.63 이상, PBS 코드를 쓰는 AKEP 웹과 함께 적용합니다. 여러 번 실행해도 됩니다.
SET XACT_ABORT ON;
SET LOCK_TIMEOUT 10000;
BEGIN TRY
    BEGIN TRANSACTION;

    -- P13~P16 은 새 코드가 없습니다. 자료가 있으면 바꾸지 않고 멈춥니다.
    IF EXISTS (SELECT 1 FROM dbo.TB_PC_CONDITION WHERE LTRIM(RTRIM(DEVICE_CODE)) IN ('P13','P14','P15','P16'))
       OR EXISTS (SELECT 1 FROM dbo.AKPROD_CPVC_JOURNAL WHERE LTRIM(RTRIM(MACHINE_NO)) IN ('P13','P14','P15','P16'))
        THROW 50001, N'P13~P16 호기 자료가 있습니다. 확인 후 다시 실행하세요.', 1;

    DECLARE @code TABLE (old varchar(3) PRIMARY KEY, new varchar(5) NOT NULL);
    INSERT INTO @code
    SELECT 'P' + n, 'PBS' + n
    FROM (VALUES ('01'),('02'),('03'),('04'),('05'),('06'),('07'),('08'),('09'),('10'),('11'),('12')) v(n);

    DECLARE @pc int, @journal int;

    UPDATE t SET DEVICE_CODE = c.new,
        JSON1 = REPLACE(t.JSON1, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"'),
        JSON2 = REPLACE(t.JSON2, N'"MACHINE":"' + c.old + N'"', N'"MACHINE":"' + c.new + N'"')
    FROM dbo.TB_PC_CONDITION t JOIN @code c ON LTRIM(RTRIM(t.DEVICE_CODE)) = c.old;
    SET @pc = @@ROWCOUNT;

    UPDATE t SET MACHINE_NO = c.new,
        FORM_JSON = REPLACE(t.FORM_JSON, N'"machine":"' + c.old + N'"', N'"machine":"' + c.new + N'"')
    FROM dbo.AKPROD_CPVC_JOURNAL t JOIN @code c ON LTRIM(RTRIM(t.MACHINE_NO)) = c.old;
    SET @journal = @@ROWCOUNT;

    -- 컬럼이나 JSON에 이전 코드가 하나라도 남으면 전부 취소합니다.
    IF EXISTS (SELECT 1 FROM dbo.TB_PC_CONDITION t JOIN @code c ON c.old IN (
            LTRIM(RTRIM(t.DEVICE_CODE)), JSON_VALUE(t.JSON1, '$.MACHINE'), JSON_VALUE(t.JSON2, '$.MACHINE')))
       OR EXISTS (SELECT 1 FROM dbo.AKPROD_CPVC_JOURNAL t JOIN @code c ON c.old IN (
            LTRIM(RTRIM(t.MACHINE_NO)), JSON_VALUE(t.FORM_JSON, '$.machine')))
        THROW 50002, N'이전 호기 코드가 남아 있습니다. 변경 없이 취소합니다.', 1;

    COMMIT TRANSACTION;
    SELECT @pc AS TB_PC_CONDITION, @journal AS AKPROD_CPVC_JOURNAL;
END TRY
BEGIN CATCH
    IF @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
    THROW;
END CATCH;
