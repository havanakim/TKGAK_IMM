-- Original HMI photos of TB_PC_CONDITION captures. Run once in akProd's configured DB_NAME.
-- The app keeps working before this runs: it keeps photos on the device and uploads them once the table exists.
--
--   IMAGE_ID   the capture JSON's ORIGINAL_IMAGE_ID (UUID; also METERING_ORIGINAL_IMAGE_ID in 공정일지)
--   SEQ        photo number 1..10 within the capture
--   USER_ID    login of the device that uploaded the photo
--   BYTES      original file size; SHA256 its hash. The app checks both before commit and after download.
--   IMAGE      the original file as captured (JPEG/HEIC… unchanged)
SET XACT_ABORT ON;
BEGIN TRY
    BEGIN TRANSACTION;

    IF OBJECT_ID(N'dbo.TB_PC_CONDITION_PHOTO',N'U') IS NOT NULL
        THROW 50001,N'TB_PC_CONDITION_PHOTO 테이블이 이미 있습니다. 다시 실행하지 않습니다.',1;

    CREATE TABLE dbo.TB_PC_CONDITION_PHOTO (
        IMAGE_ID char(36) NOT NULL,
        SEQ tinyint NOT NULL CONSTRAINT CK_TB_PC_CONDITION_PHOTO_SEQ CHECK (SEQ BETWEEN 1 AND 10),
        USER_ID nvarchar(100) NOT NULL,
        BYTES int NOT NULL CONSTRAINT CK_TB_PC_CONDITION_PHOTO_BYTES CHECK (BYTES BETWEEN 1 AND 30000000),
        SHA256 binary(32) NOT NULL,
        IMAGE varbinary(max) NOT NULL,
        INSERT_AT datetime2(3) NOT NULL CONSTRAINT DF_TB_PC_CONDITION_PHOTO_INSERT_AT DEFAULT SYSDATETIME(),
        CONSTRAINT PK_TB_PC_CONDITION_PHOTO PRIMARY KEY (IMAGE_ID, SEQ)
    );

    COMMIT TRANSACTION;
END TRY
BEGIN CATCH
    IF @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
    THROW;
END CATCH;
