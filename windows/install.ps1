<#
.SYNOPSIS
  Builds Slot Follow for Windows, installs it for the current user and starts it.
.DESCRIPTION
  Installs to %LocalAppData%\Programs\SlotFollow. Your settings are kept.
  Needs the .NET SDK to build and the .NET 10 Desktop Runtime to run.
.EXAMPLE
  .\install.ps1
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$target = Join-Path $env:LOCALAPPDATA 'Programs\SlotFollow'
$exe = Join-Path $target 'SlotFollow.exe'
$build = Join-Path $PSScriptRoot 'bin\publish'

dotnet publish (Join-Path $PSScriptRoot 'SlotFollow.csproj') -c Release -o $build -nologo -v quiet
if ($LASTEXITCODE -ne 0)
{
  throw 'The build failed.'
}
$running = Get-Process SlotFollow -ErrorAction SilentlyContinue | Where-Object Path -EQ $exe
if ($running)
{
  $running | Stop-Process
  $running | Wait-Process -Timeout 10
}
New-Item -ItemType Directory -Force $target | Out-Null
# Windows can hold on to the files for a moment after the program has closed.
for ($attempt = 1; ; $attempt++)
{
  try
  {
    Copy-Item (Join-Path $build '*') $target -Recurse -Force
    break
  }
  catch [System.IO.IOException]
  {
    if ($attempt -eq 10)
    {
      throw
    }
    Start-Sleep -Milliseconds 500
  }
}
Start-Process $exe
