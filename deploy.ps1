<#
.SYNOPSIS
  Builds Slot Follow, installs it on a device, grants its permissions and starts it.
.PARAMETER Device
  Serial number or address, as listed by adb devices.
.EXAMPLE
  .\deploy.ps1 my-tablet:5555
#>
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSReviewUnusedParameter', '', Justification = 'Used inside the script blocks')]
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Device)

$ErrorActionPreference = 'Stop'
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$package = 'pro.rodrigofd.slotfollow'

function Invoke-Native([scriptblock]$Command)
{
  & $Command
  if ($LASTEXITCODE -ne 0)
  {
    throw "Failed with exit code ${LASTEXITCODE}: $Command"
  }
}

Push-Location $PSScriptRoot
try
{
  Invoke-Native { cmd /c '.\gradlew.bat assembleDebug --console=plain -q' }
  Invoke-Native { & $adb -s $Device install -r app\build\outputs\apk\debug\app-debug.apk }
  foreach ($permission in 'BLUETOOTH_CONNECT', 'POST_NOTIFICATIONS')
  {
    Invoke-Native { & $adb -s $Device shell pm grant $package "android.permission.$permission" }
  }
  # Exempt from battery optimisation, so Android leaves the service alone.
  Invoke-Native { & $adb -s $Device shell cmd deviceidle whitelist "+$package" }
  Invoke-Native { & $adb -s $Device shell am start -n "$package/.MainActivity" }
}
finally
{
  Pop-Location
}
