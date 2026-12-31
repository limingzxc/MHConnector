#Requires -Version 7.4
# JDK 17 + Android SDK 34+。默认使用项目本地调试签名，发布时请显式传入签名参数。
[CmdletBinding()]
param(
    [switch]$PreviewOnly,
    [switch]$HistoryOnly,
    [string]$Sdk = ($env:ANDROID_HOME ?? $env:ANDROID_SDK_ROOT ?? "$env:LOCALAPPDATA/Android/Sdk"),
    [string]$Platform,
    [string]$BuildTools,
    [string]$KeyStore,
    [string]$PassFile,
    [string]$KeyAlias = 'androiddebugkey'
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if ($PreviewOnly -and $HistoryOnly) { throw '-PreviewOnly 和 -HistoryOnly 不能同时使用。' }
Push-Location $PSScriptRoot
try {
    if (!$Platform) {
        $Platform = (Get-ChildItem "$Sdk/platforms" -Directory |
            Where-Object Name -Match '^android-[0-9]+(\.[0-9]+)?$' |
            Sort-Object { [double]::Parse($_.Name.Substring(8), [CultureInfo]::InvariantCulture) } -Descending |
            Select-Object -First 1).Name
    }
    if (!$BuildTools) {
        $BuildTools = (Get-ChildItem "$Sdk/build-tools" -Directory |
            Where-Object Name -Match '^\d+\.\d+\.\d+$' |
            Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1).Name
    }
    $bt = "$Sdk/build-tools/$BuildTools"
    $android = "$Sdk/platforms/$Platform/android.jar"
    if (!(Test-Path $android) -or $Platform -notmatch '^android-(\d+)' -or [int]$Matches[1] -lt 34) {
        throw '请安装 Android SDK 34 或更高版本，并通过 -Sdk 和 -Platform 指定路径与平台。'
    }
    $work = 'build/pack-' + [guid]::NewGuid().ToString('N')
    New-Item -ItemType Directory -Force -Path "$work/gen","$work/classes","$work/dex",'out' | Out-Null
    $root, $app = if ($PreviewOnly) { 'preview', 'MHHistory' }
                  elseif ($HistoryOnly) { 'backfill', 'MHBackfill' }
                  else { '.', 'MHConnector' }
    $version = ([xml](Get-Content "$root/AndroidManifest.xml" -Raw -Encoding utf8)).manifest.versionName
    $apk = "out/$app-$version.apk"
    Write-Host "Building $apk ($Platform, Build Tools $BuildTools)"

    & "$bt/aapt2.exe" compile --dir res -o "$work/res.zip"
    & "$bt/aapt2.exe" link -o "$work/unsigned.apk" -I $android --manifest "$root/AndroidManifest.xml" --java "$work/gen" -R "$work/res.zip" -A "$root/assets" --auto-add-overlay
    $sources = (Get-ChildItem "$root/src","$work/gen" -Recurse -Filter '*.java' -File).FullName
    if ($PreviewOnly -or $HistoryOnly) {
        $shared = Get-Content -LiteralPath 'preview/shared-sources.txt' -Encoding utf8
        if ($HistoryOnly) { $shared += 'HistoryJob', 'HistoryWriter' }
        $sources += $shared | ForEach-Object { "src/com/operit/mhconnector/$_.java" }
    }
    javac -source 8 -target 8 -nowarn -encoding UTF-8 -bootclasspath "$android;$bt/core-lambda-stubs.jar" -classpath libs/api-82.jar -d "$work/classes" @sources
    jar --create --file "$work/classes.jar" --no-manifest -C "$work/classes" .
    java -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 21 --release --lib $android --classpath libs/api-82.jar --output "$work/dex" "$work/classes.jar"
    jar --update --file "$work/unsigned.apk" -C "$work/dex" .
    & "$bt/zipalign.exe" -f -p 4 "$work/unsigned.apk" "$work/aligned.apk"

    if (!$KeyStore -and !$PassFile) {
        $KeyStore = 'build/local-debug.jks'
        $PassFile = 'build/local-debug.password'
        if (!(Test-Path $KeyStore) -and !(Test-Path $PassFile)) {
            [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)) |
                Set-Content -Path $PassFile -Encoding ascii
            keytool -genkeypair -keystore $KeyStore -storepass:file $PassFile -keypass:file $PassFile -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=MHConnector Local Debug,O=Android,C=US'
        }
    }
    if (!$KeyStore -or !$PassFile -or !(Test-Path $KeyStore) -or !(Test-Path $PassFile)) {
        throw '请同时提供已有的 -KeyStore 和 -PassFile。'
    }
    java -jar "$bt/lib/apksigner.jar" sign --ks $KeyStore --ks-pass "file:$PassFile" --ks-key-alias $KeyAlias --min-sdk-version 21 --v4-signing-enabled false --out $apk "$work/aligned.apk"
    java -jar "$bt/lib/apksigner.jar" verify --verbose $apk
    & "$bt/zipalign.exe" -c -p 4 $apk
    Get-FileHash -Algorithm SHA256 $apk | Format-List Hash,Path
} finally {
    Pop-Location
}
