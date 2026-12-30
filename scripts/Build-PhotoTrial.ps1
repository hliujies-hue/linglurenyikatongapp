# Only enable the secondary, isolated entry for an explicit local build.
$ErrorActionPreference = 'Stop'
$prior = $env:ORG_GRADLE_PROJECT_localFaceTrial
try {
  $env:ORG_GRADLE_PROJECT_localFaceTrial='true'
  & (Join-Path $PSScriptRoot 'Build-Demo.ps1')
  $apk=Join-Path (Split-Path $PSScriptRoot -Parent) 'demo-work/app/build/outputs/apk/release/app-release.apk'
  $aapt=Get-ChildItem -LiteralPath "$env:LOCALAPPDATA/Android/Sdk/build-tools" -Recurse -Filter aapt.exe |
    Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
  $xml=(& $aapt dump xmltree $apk AndroidManifest.xml | Out-String)
  if($LASTEXITCODE -ne 0 -or !$xml.Contains('PhotoTrialActivity') -or !$xml.Contains('PhotoTrialService') -or !$xml.Contains(':photo_trial')) { throw 'Local trial entry missing' }
  Write-Host 'LOCAL USB TRIAL ONLY. Do not upload this APK.'
} finally { $env:ORG_GRADLE_PROJECT_localFaceTrial=$prior }
