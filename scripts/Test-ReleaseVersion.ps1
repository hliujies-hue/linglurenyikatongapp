param([Parameter(Mandatory)][string]$AppDirectory)
$ErrorActionPreference = 'Stop'
$gradle = Get-Content -Encoding UTF8 -LiteralPath (Join-Path $AppDirectory 'build.gradle') -Raw
$protocol = Get-Content -Encoding UTF8 -LiteralPath (Join-Path $AppDirectory 'src/main/java/com/lingluren/yikatong/terminal/TerminalProtocol.java') -Raw
$versionCode = [regex]::Match($gradle, '\bversionCode\s+(\d+)').Groups[1].Value
$versionName = [regex]::Match($gradle, '\bversionName\s+"([^"]+)"').Groups[1].Value
$protocolVersion = [regex]::Match($protocol, '\bVERSION\s*=\s*"([^"]+)"').Groups[1].Value
if(-not $versionCode -or -not $versionName -or $versionName -cne $protocolVersion) { throw 'APP版本与协议诊断版本不一致。' }
if($versionName.Contains('4') -or $versionCode.Contains('4')) { throw '新安装包的版本名和版本码都不能含数字 4，请跳到下一个更高版本。' }
[PSCustomObject]@{Name=$versionName;Code=$versionCode}
