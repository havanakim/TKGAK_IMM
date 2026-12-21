-- CPVC 사출 공정일지 제품코드(품번) 컬럼 (앱 1.3.45~). Apply to akProd local.properties DB_NAME.
-- dbo.AKPROD_CPVC_JOURNAL 에 PRODUCT_CD 를 더하고, 이미 올라온 일지는 FORM_JSON 의 productCode 로 채웁니다.
-- 여러 번 실행해도 됩니다. 기존 컬럼과 데이터는 바꾸지 않습니다.
SET XACT_ABORT ON;
BEGIN TRANSACTION;
IF COL_LENGTH(N'dbo.AKPROD_CPVC_JOURNAL', N'PRODUCT_CD') IS NULL
    ALTER TABLE dbo.AKPROD_CPVC_JOURNAL ADD PRODUCT_CD nvarchar(50) NULL;  -- 품목 선택으로 정해진 제품코드(품번)
EXEC (N'UPDATE dbo.AKPROD_CPVC_JOURNAL
          SET PRODUCT_CD = NULLIF(LTRIM(RTRIM(JSON_VALUE(FORM_JSON, ''$.productCode''))), N'''')
        WHERE PRODUCT_CD IS NULL AND JSON_VALUE(FORM_JSON, ''$.productCode'') IS NOT NULL;');
COMMIT TRANSACTION;
