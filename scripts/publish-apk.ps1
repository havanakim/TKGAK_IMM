<#
  새 APK를 사내 업데이트 테이블(dbo.AKPROD_APP_RELEASE, scripts/app-release-schema.sql)에 올립니다.
  태블릿은 다음 로그인 때 새 버전을 안내하고 받아 설치합니다.

  사용 예 (프로젝트 폴더에서):
    .\gradlew.bat :app:assembleDebug
    .\scripts\publish-apk.ps1 -Notes "공정일지 서버 저장"

  버전 번호는 APK 옆의 output-metadata.json(빌드가 만든 파일)에서 읽습니다.
  DB 접속 정보는 local.properties(DB_IP, DB_PORT, DB_NAME, DB_USER, DB_PASSWORD)를 씁니다.
  태블릿에 설치된 앱과 같은 서명 키로 빌드한 APK만 설치됩니다.
#>
param(
    [string]$Apk = "$PSScriptRoot\..\app\build\outputs\apk\debug\app-debug.apk",
    [string]$Notes = "",
    [switch]$Replace   # 같은 VERSION_CODE가 이미 있으면 덮어씁니다.
)
$ErrorActionPreference = 'Stop'
$apkPath = (Resolve-Path $Apk).Path
$meta = Get-Content (Join-Path (Split-Path $apkPath) 'output-metadata.json') -Raw | ConvertFrom-Json
$element = $meta.elements | Where-Object { $_.outputFile -eq (Split-Path $apkPath -Leaf) } | Select-Object -First 1
if (-not $element) { throw "output-metadata.json 에 $(Split-Path $apkPath -Leaf) 정보가 없습니다. 다시 빌드하세요." }
$code = [int]$element.versionCode; $name = [string]$element.versionName

$props = @{}
Get-Content "$PSScriptRoot\..\local.properties" | Where-Object { $_ -match '^\s*([A-Z_]+)\s*=(.*)$' } |
    ForEach-Object { $props[$Matches[1]] = $Matches[2].Trim() }
foreach ($k in 'DB_IP', 'DB_PORT', 'DB_NAME', 'DB_USER', 'DB_PASSWORD') { if (-not $props[$k]) { throw "local.properties 에 $k 가 없습니다." } }

$bytes = [IO.File]::ReadAllBytes($apkPath)
$sha = -join ([Security.Cryptography.SHA256]::Create().ComputeHash($bytes) | ForEach-Object { $_.ToString('x2') })
Write-Host ("APK {0} ({1}) {2:N1} MB sha256 {3}" -f $name, $code, ($bytes.Length / 1MB), $sha)

$builder = New-Object System.Data.SqlClient.SqlConnectionStringBuilder
$builder['Data Source'] = "$($props.DB_IP),$($props.DB_PORT)"
$builder['Initial Catalog'] = $props.DB_NAME
$builder['User ID'] = $props.DB_USER
$builder['Password'] = $props.DB_PASSWORD
$builder['Connect Timeout'] = 15
$connection = New-Object System.Data.SqlClient.SqlConnection $builder.ConnectionString
$connection.Open()
try {
    $command = $connection.CreateCommand()
    $command.CommandTimeout = 600
    $command.CommandText = "SELECT OBJECT_ID(N'dbo.AKPROD_APP_RELEASE',N'U')"
    if ($command.ExecuteScalar() -is [DBNull]) { throw "dbo.AKPROD_APP_RELEASE 가 없습니다. scripts/app-release-schema.sql 을 먼저 실행하세요." }
    $command.CommandText = "SELECT COUNT(*) FROM dbo.AKPROD_APP_RELEASE WHERE VERSION_CODE = @code"
    [void]$command.Parameters.AddWithValue('@code', $code)
    $exists = [int]$command.ExecuteScalar() -gt 0
    if ($exists -and -not $Replace) { throw "VERSION_CODE $code 가 이미 있습니다. build.gradle.kts 의 versionCode 를 올리거나 -Replace 를 쓰세요." }
    $command.CommandText = if ($exists) {
        "UPDATE dbo.AKPROD_APP_RELEASE SET VERSION_NAME=@name, APK=@apk, APK_BYTES=@bytes, SHA256=@sha, NOTES=@notes, ACTIVE=1, CREATED_AT=SYSDATETIME() WHERE VERSION_CODE=@code"
    } else {
        "INSERT INTO dbo.AKPROD_APP_RELEASE (VERSION_CODE, VERSION_NAME, APK, APK_BYTES, SHA256, NOTES) VALUES (@code, @name, @apk, @bytes, @sha, @notes)"
    }
    [void]$command.Parameters.AddWithValue('@name', $name)
    $apkParam = $command.Parameters.Add('@apk', [Data.SqlDbType]::VarBinary, -1); $apkParam.Value = $bytes
    [void]$command.Parameters.AddWithValue('@bytes', $bytes.Length)
    [void]$command.Parameters.AddWithValue('@sha', $sha)
    $notesParam = $command.Parameters.Add('@notes', [Data.SqlDbType]::NVarChar, 500)
    $notesParam.Value = if ($Notes) { $Notes } else { [DBNull]::Value }
    [void]$command.ExecuteNonQuery()
    Write-Host "올렸습니다: $name ($code). 태블릿은 다음 로그인 때 업데이트를 안내합니다."
} finally {
    $connection.Close()
}
