-- 사내 앱 업데이트 (앱 1.3.21~). Apply to akProd local.properties DB_NAME. No existing table is changed.
-- scripts/publish-apk.ps1 이 새 APK를 이 테이블에 올리고, 태블릿은 로그인할 때 ACTIVE=1 인 가장 높은 VERSION_CODE를 받아 설치합니다.
-- 배포를 되돌리려면: UPDATE dbo.AKPROD_APP_RELEASE SET ACTIVE = 0 WHERE VERSION_CODE = <번호>;
SET XACT_ABORT ON;
BEGIN TRANSACTION;
IF OBJECT_ID(N'dbo.AKPROD_APP_RELEASE',N'U') IS NULL
BEGIN
    CREATE TABLE dbo.AKPROD_APP_RELEASE (
        VERSION_CODE int NOT NULL CONSTRAINT PK_AKPROD_APP_RELEASE PRIMARY KEY,
        VERSION_NAME nvarchar(20) NOT NULL,
        APK varbinary(max) NOT NULL,
        APK_BYTES int NOT NULL,
        SHA256 char(64) NOT NULL,                -- 소문자 16진수
        NOTES nvarchar(500) NULL,                -- 업데이트 안내에 보이는 변경 내용
        ACTIVE bit NOT NULL CONSTRAINT DF_AKPROD_APP_RELEASE_ACTIVE DEFAULT 1,
        CREATED_AT datetime2(3) NOT NULL CONSTRAINT DF_AKPROD_APP_RELEASE_CREATED DEFAULT SYSDATETIME(),
        CONSTRAINT CK_AKPROD_APP_RELEASE_BYTES CHECK(APK_BYTES > 0 AND DATALENGTH(APK) = APK_BYTES)
    );
END;
COMMIT TRANSACTION;
