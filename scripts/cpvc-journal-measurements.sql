-- CPVC 사출 공정일지 측정값을 일지 1건 = 1행, 측정 항목 = 열로 펼쳐 조회합니다 (읽기 전용).
-- 일자별/호기별/제품별로 정렬합니다. 아래 조건을 바꿔 실행하세요 (NULL 이면 전체).
-- 측정 항목은 일지마다 다를 수 있어(화면 종류에 따라 HP4·S0 등), 조회 범위에 있는 항목만 열이 됩니다.
-- SQL Server 2016 (STRING_AGG 없음) 에서 동작하도록 FOR XML PATH 로 열 목록을 만듭니다.
DECLARE @from    date         = '2026-12-01';   -- 작업일 시작 (포함)
DECLARE @to      date         = '2026-12-31';   -- 작업일 끝 (포함)
DECLARE @machine nvarchar(50) = NULL;           -- 호기, 예: N'CPS05'
DECLARE @product nvarchar(50) = NULL;           -- 제품코드, 예: N'2202020I10007'

DECLARE @cols nvarchar(max) = STUFF((
    SELECT N',' + QUOTENAME(k.[key])
    FROM (
        SELECT DISTINCT m.[key]
        FROM dbo.AKPROD_CPVC_JOURNAL j
        CROSS APPLY OPENJSON(j.FORM_JSON, '$.measurements') m
        WHERE j.DELETED = 0
          AND j.WORK_DATE BETWEEN @from AND @to
          AND (@machine IS NULL OR j.MACHINE_NO = @machine)
          AND (@product IS NULL OR j.PRODUCT_CD = @product)
    ) k
    ORDER BY k.[key]
    FOR XML PATH(''), TYPE).value('.', 'nvarchar(max)'), 1, 1, N'');

IF @cols IS NULL
BEGIN
    SELECT N'조건에 맞는 공정일지가 없습니다.' AS 결과;
    RETURN;
END;

DECLARE @sql nvarchar(max) = N'
SELECT p.작업일, p.작성시간, p.호기, p.근무조, p.제품코드, p.품목, p.규격, p.등록분류, p.작성자, ' + @cols + N', p.JOURNAL_UID
FROM (
    SELECT j.JOURNAL_UID,
           j.WORK_DATE                                     AS 작업일,
           JSON_VALUE(j.FORM_JSON, ''$.time'')             AS 작성시간,
           j.MACHINE_NO                                    AS 호기,
           j.SHIFT                                         AS 근무조,
           j.PRODUCT_CD                                    AS 제품코드,
           JSON_VALUE(j.FORM_JSON, ''$.item'')             AS 품목,
           JSON_VALUE(j.FORM_JSON, ''$.spec'')             AS 규격,
           JSON_VALUE(j.FORM_JSON, ''$.registrationType'') AS 등록분류,
           j.WRITER_NAME                                   AS 작성자,
           m.[key]                                         AS 항목,
           m.[value]                                       AS 값
    FROM dbo.AKPROD_CPVC_JOURNAL j
    CROSS APPLY OPENJSON(j.FORM_JSON, ''$.measurements'') m
    WHERE j.DELETED = 0
      AND j.WORK_DATE BETWEEN @from AND @to
      AND (@machine IS NULL OR j.MACHINE_NO = @machine)
      AND (@product IS NULL OR j.PRODUCT_CD = @product)
) s
PIVOT (MAX(값) FOR 항목 IN (' + @cols + N')) p
ORDER BY p.작업일, p.호기, p.제품코드, p.작성시간;';

EXEC sp_executesql @sql,
    N'@from date, @to date, @machine nvarchar(50), @product nvarchar(50)',
    @from, @to, @machine, @product;
