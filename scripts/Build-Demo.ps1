param([switch]$DeferTests,[string]$QueueJob = '')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$work = Join-Path $root 'demo-work'
if($QueueJob -and -not (Test-Path -LiteralPath (Join-Path $root 'signing.properties') -PathType Leaf)) { throw 'Queued builds require ORIGINAL signing.properties; key generation is forbidden' }
$verified = Join-Path $work 'app\build\outputs\apk\release\app-release.verified.json'
if(Test-Path -LiteralPath $verified) { Remove-Item -LiteralPath $verified -Force }
if(-not (Test-Path (Join-Path $work 'gradlew.bat'))) { throw 'Demo working copy missing' }
if(-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe'))) {
 $candidate = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'
 if(-not (Test-Path (Join-Path $candidate 'bin\javac.exe'))) { throw 'Set JAVA_HOME to JDK 17' }
 $env:JAVA_HOME=$candidate
}
$env:PATH = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:PATH
& java -version
if($DeferTests) {
 Write-Warning 'TESTS_DEFERRED：仅构建 APK，并校验签名和必要权限；主机测试、Lint、单元测试延后，尚未验收。'
} else {
 & (Join-Path $PSScriptRoot 'Test-Client.ps1')
}
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
if(-not (Test-Path (Join-Path $env:ANDROID_HOME 'platforms\android-29\android.jar'))) { throw 'Android platform 29 missing' }
if(-not (Test-Path (Join-Path $env:ANDROID_HOME 'platforms\android-34\android.jar'))) { throw 'Android platform 34 missing' }
[IO.File]::WriteAllText((Join-Path $work 'local.properties'),'sdk.dir='+$env:ANDROID_HOME.Replace('\','/')+"`n",(New-Object Text.UTF8Encoding($false)))
& (Join-Path $PSScriptRoot 'Apply-Demo.ps1')
if($QueueJob) { & (Join-Path $PSScriptRoot 'Apply-QueuedBuild.ps1') -JobFile $QueueJob }
$signing = Join-Path $root 'signing.properties'
if(-not (Test-Path -LiteralPath $signing)) {
 if($QueueJob) { throw 'Original signing disappeared; queued build cannot generate a key' }
 $dir = Join-Path $env:USERPROFILE '.yikatong-signing'
 New-Item -ItemType Directory -Force -Path $dir | Out-Null
 $key = Join-Path $dir 'terminal-release.jks'
 if(Test-Path -LiteralPath $key) { throw 'Existing key found. Restore signing.properties; do not replace the key.' }
 $bytes = New-Object byte[] 32
 $rng = [Security.Cryptography.RandomNumberGenerator]::Create();$rng.GetBytes($bytes);$rng.Dispose()
 $password = [Convert]::ToBase64String($bytes);$env:YKT_SIGN_PASSWORD=$password
 try {
  & (Join-Path $env:JAVA_HOME 'bin\keytool.exe') -genkeypair -keystore $key -storetype JKS -alias yikatong-terminal -keyalg RSA -keysize 3072 -validity 10000 -storepass:env YKT_SIGN_PASSWORD -keypass:env YKT_SIGN_PASSWORD -dname 'CN=Lingluren Terminal, O=Lingluren, C=CN'
  if($LASTEXITCODE -ne 0) { throw 'Signing key generation failed' }
  $content = 'storeFile='+$key.Replace('\','/')+"`nstorePassword=$password`nkeyAlias=yikatong-terminal`nkeyPassword=$password`n"
  [IO.File]::WriteAllText($signing,$content,(New-Object Text.UTF8Encoding($false)))
  $backup = Join-Path $dir 'signing.properties'
  [IO.File]::WriteAllText($backup,$content,(New-Object Text.UTF8Encoding($false)))
  $identity=[Security.Principal.WindowsIdentity]::GetCurrent().Name
  foreach($file in @($key,$signing,$backup)) {
   & icacls.exe $file /inheritance:r /grant:r "${identity}:(F)" | Out-Null
   if($LASTEXITCODE -ne 0) { throw 'Signing-file permissions failed' }
  }
  Write-Host ('Keep a secure backup of: '+$dir)
 } finally { Remove-Item Env:YKT_SIGN_PASSWORD -ErrorAction SilentlyContinue;$password=$null }
}
Push-Location $work
try {
 $tasks = @(':app:assembleRelease')
 if(-not $DeferTests) { $tasks += @(':app:lintRelease', ':app:testReleaseUnitTest') }
 & .\gradlew.bat --no-daemon @tasks
 if($LASTEXITCODE -ne 0) {
  $lintReport = Join-Path $work 'app\build\intermediates\lint_intermediate_text_report\release\lint-results-release.txt'
  if(-not $DeferTests -and (Test-Path -LiteralPath $lintReport)) {
   Write-Host ('Lint report (may include previous run results): '+$lintReport)
   $lintErrors = @(Select-String -LiteralPath $lintReport -Encoding UTF8 -Pattern '\bError:' -Context 0,2)
   foreach($issue in $lintErrors) {
    Write-Host $issue.Line
    foreach($line in $issue.Context.PostContext) { Write-Host $line }
    Write-Host ''
   }
   Select-String -LiteralPath $lintReport -Encoding UTF8 -Pattern '^\s*\d+ errors?,.*warnings?' | ForEach-Object { Write-Host $_.Line }
   if($lintErrors.Count -eq 0) { Write-Host 'No error entry in this Lint report; check the Gradle failure above.' }
  }
  throw 'Demo build failed; do not install an older APK'
 }
 $apk = Join-Path $work 'app\build\outputs\apk\release\app-release.apk'
 if(-not (Test-Path $apk)) { throw 'APK not found' }
 $tools = @(Get-ChildItem (Join-Path $env:ANDROID_HOME 'build-tools') -Recurse -Filter 'apksigner.bat' | Sort-Object FullName -Descending)
 if($tools.Count -eq 0) { throw 'apksigner missing' }
 & $tools[0].FullName verify --verbose --print-certs $apk
 if($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
 $aapt = Join-Path $tools[0].DirectoryName 'aapt.exe'
 if(-not (Test-Path -LiteralPath $aapt)) { throw 'aapt missing; cannot verify final APK permissions' }
 $permissions = & $aapt dump permissions $apk
 if($LASTEXITCODE -ne 0) { throw 'Cannot inspect final APK permissions' }
 foreach($permission in @('WAKE_LOCK','FOREGROUND_SERVICE','FOREGROUND_SERVICE_DATA_SYNC','POST_NOTIFICATIONS')) {
  if(($permissions | Out-String) -notmatch "android\.permission\.$permission\b") { throw "Missing sync permission: $permission" }
 }
 $manifest = & $aapt dump xmltree $apk AndroidManifest.xml
 if($LASTEXITCODE -ne 0) { throw 'Cannot inspect final APK manifest' }
 if(($permissions | Out-String) -match 'android\.permission\.RECORD_AUDIO' -or
    ($manifest | Out-String) -match 'android\.intent\.action\.TTS_SERVICE') {
  throw 'Built-in voice should not request microphone access or look for system synthesizers'
 }
 # An APK may build successfully even when its assets cannot be opened by openFd.
 Add-Type -AssemblyName System.IO.Compression.FileSystem
 $zip = [System.IO.Compression.ZipFile]::OpenRead($apk)
 try {
  # Guard the installed SDK contract, even in a deferred build. Parse the
  # supplied Demo's string literals so paths track the vendor model revision.
  $required = @('license.ini','license_t509.ini','license_yijia.ini','terminal-device-20261023.webp','terminal-scenic-20261023.webp')
  $global = [IO.File]::ReadAllText((Join-Path $work 'datalibrary/src/main/java/com/example/datalibrary/model/GlobalSet.java'))
  $models = @{}
  foreach($match in [regex]::Matches($global,'public\s+static\s+final\s+String\s+(\w+)\s*=\s*PATH\s*\+\s*([^;]+);')) {
   $models[$match.Groups[1].Value] = $match.Groups[2].Value.Trim() -replace '"\s*\+\s*"','' -replace '"',''
  }
  $keys = @('DETECT_VIS_MODEL','ALIGN_RGB_MODEL','BLUR_MODEL','OCCLUSION_MODEL',
   'LIVE_VIS_MODEL','LIVE_NIR_MODEL','LIVE_DEPTH_MODEL','LIVE_VIS_2DMASK_MODEL','LIVE_VIS_HAND_MODEL',
   'LIVE_VIS_REFLECTION_MODEL','RECOGNIZE_IDPHOTO_MODEL','RECOGNIZE_VIS_MODEL','RECOGNIZE_NIR_MODEL',
   'SAFETY_HAT','MOUTH_MASK','DARK_ENHANCE_MODEL')
  $engine = [IO.File]::ReadAllText((Join-Path $work 'app/src/main/java/com/lingluren/yikatong/terminal/TerminalFaceEngine.java'))
  foreach($match in [regex]::Matches($engine,'GlobalSet\.(\w+)')) { $keys += $match.Groups[1].Value }
  foreach($key in ($keys | Sort-Object -Unique)) {
   if(!$models[$key]) { throw "Unknown SDK model reference: $key" }
   $required += $models[$key]
  }
  foreach($asset in $required) {
   $entry = $zip.GetEntry('assets/' + $asset)
   if(!$entry -or $entry.Length -le 0) { throw "Missing required asset: $asset" }
  }
  if($zip.Entries.FullName -match '^assets/merge\w+Assets/') { throw 'Duplicate merged assets in APK' }
  $omitted = Get-Content -LiteralPath (Join-Path $root 'overlays/app/terminal-asset-exclusions.txt') -Encoding UTF8
  foreach($asset in $omitted) {
   if($asset -and !$asset.StartsWith('#') -and $zip.GetEntry('assets/' + $asset)) { throw "Unexpected demo or duplicate asset: $asset" }
  }
  if($zip.Entries.FullName -match '^assets/(voice/.*\.wav|terminal-(device|scenic)-20261023\.png)$') {
   throw 'Original media packaged alongside compressed copies'
  }
  $masters = @(Get-ChildItem -LiteralPath (Join-Path $root 'overlays/app/src/main/assets/voice') -Filter '*.wav' -File)
  foreach($master in $masters) {
   if(!$zip.GetEntry('assets/voice/' + $master.BaseName + '.mp3')) { throw "Prompt missing: $($master.BaseName)" }
  }
  $clips = @(Get-ChildItem -LiteralPath (Join-Path $root 'overlays/app/src/main/assets/voice') -Filter '*.mp3' -File)
  if($clips.Count -lt 20 -or $masters.Count -ne $clips.Count) { throw 'Missing offline voice assets' }
  foreach($clip in $clips) {
   $entry = $zip.GetEntry('assets/voice/' + $clip.Name)
   if(!$entry -or $entry.Length -ne $clip.Length -or $entry.CompressedLength -ne $entry.Length) {
    throw "Missing or compressed voice prompt: $($clip.Name)"
   }
  }
 } finally { $zip.Dispose() }
 Write-Host "PASS: $($clips.Count) embedded voice clips, no system speech or microphone requirement"
 $syncServices = @(($manifest -join "`n") -split '(?m)^\s*E: ' | Where-Object { $_ -match '^service ' -and $_ -match 'com\.lingluren\.yikatong\.terminal\.TerminalSyncService"' })
 if($syncServices.Count -ne 1 -or
    $syncServices[0] -notmatch 'android:exported\([^)]+\)=\(type 0x12\)0x0\b' -or
    $syncServices[0] -notmatch 'android:stopWithTask\([^)]+\)=\(type 0x12\)0xffffffff\b' -or
    $syncServices[0] -notmatch 'android:foregroundServiceType\([^)]+\)=\(type 0x11\)0x1\b') {
  throw 'Expected a single private dataSync service stopping with its task in the final APK'
 }
 if(($permissions | Out-String) -match 'android\.permission\.READ_PHONE_STATE') { throw 'READ_PHONE_STATE still present in final APK; fingerprint compatibility fix was not applied' }
 $badging = (& $aapt dump badging $apk | Out-String)
 if($LASTEXITCODE -ne 0 -or $badging -notmatch "(?m)^sdkVersion:'([0-9]+)'"){
  throw 'Cannot verify the minimum Android API of the final APK'
 }
 if([int]$Matches[1] -gt 21){throw 'The final APK must support Android API 21'}
 $nativeLine = ($badging -split '\r?\n' | Where-Object { $_ -match '^native-code:' }) -join ' '
 if($nativeLine -notmatch "'arm64-v8a'" -or $nativeLine -notmatch "'armeabi-v7a'"){
  throw 'The final APK must include arm64-v8a and armeabi-v7a native libraries'
 }
 $apkHash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
 $testStatus = if($DeferTests) { 'DEFERRED' } else { 'COMPLETED' }
 $receipt = @{ sha256=$apkHash; verifiedAt=[DateTimeOffset]::Now.ToString('o'); phonePermissionRemoved=$true; testsStatus=$testStatus; businessAcceptance='NOT_VERIFIED'; deviceAcceptance='NOT_VERIFIED' } | ConvertTo-Json
 [IO.File]::WriteAllText($verified,$receipt,(New-Object Text.UTF8Encoding($false)))
 Get-FileHash -LiteralPath $apk -Algorithm SHA256
 Write-Host ('APK: '+$apk)
 if($DeferTests) { Write-Warning 'TESTS_DEFERRED：APK 已构建；未执行自动化、业务、性能或真机验收。' }
 Write-Host 'Session V2 APK built. Deploy matching platform first; complete real-phone activation, sync, admission, restart, offline retry and account-switch checks.'
} finally { Pop-Location }
