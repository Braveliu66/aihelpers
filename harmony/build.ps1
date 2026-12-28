param([string]$Studio = 'D:\APPS\DevEco Studio', [string]$PublicDir, [switch]$Prepare, [switch]$Install)
$ErrorActionPreference = 'Stop'
$previousPath = $env:Path
$previousJava = $env:JAVA_HOME
$previousSdk = $env:DEVECO_SDK_HOME
Push-Location $PSScriptRoot
try {
    $env:DEVECO_SDK_HOME = "$Studio\sdk"
    $env:JAVA_HOME = "$Studio\jbr"
    $env:Path = "$Studio\tools\node;$Studio\tools\ohpm\bin;$Studio\sdk\default\openharmony\toolchains;$env:Path"
    if (!(Test-Path -LiteralPath build-profile.json5)) {
        Copy-Item -LiteralPath build-profile.example.json5 -Destination build-profile.json5
    }
    New-Item -ItemType Directory -Force AppScope/resources/base/media | Out-Null
    Copy-Item ../Android/app/src/main/res/drawable-nodpi/wenxiaodong.png AppScope/resources/base/media/app_icon.png
    Copy-Item ../Android/app/src/main/res/drawable-nodpi/mint_coast.png AppScope/resources/base/media/mint_coast.png
    & "$Studio\tools\node\node.exe" prepare.mjs
    if ($LASTEXITCODE) { throw 'Asset preparation failed' }
    if (!$PublicDir) {
        $PublicDir = '../.local/student-public'
        if (!(Test-Path $PublicDir) -and (Get-Command git -ErrorAction SilentlyContinue)) {
            $common = git rev-parse --path-format=absolute --git-common-dir
            if ($common) { $PublicDir = Join-Path (Split-Path $common) '.local/student-public' }
        }
    }
    & "$Studio\tools\node\node.exe" gateway.mjs $PublicDir
    if ($LASTEXITCODE) { throw 'Gateway preparation failed' }
    if ($Prepare) { return }
    & "$Studio\tools\hvigor\bin\hvigorw.bat" --mode module -p product=default -p module=entry@default -p buildMode=debug assembleHap --no-daemon
    if ($LASTEXITCODE) { throw "Hvigor failed ($LASTEXITCODE)" }
    if ($Install) {
        $out = 'entry/build/default/outputs/default'
        if (!(Test-Path "$out/entry-default-signed.hap")) {
            throw 'Open Signing Configs in DevEco Studio and apply automatic signing before installation.'
        }
        $hap = Get-Item "$out/entry-default-signed.hap"
        if ($hap.LastWriteTime -lt (Get-Item "$out/entry-default-unsigned.hap").LastWriteTime) { throw 'Signed HAP is stale' }
        $result = hdc install -r $hap.FullName
        if ($LASTEXITCODE -or ($result -join ' ') -notmatch 'install bundle successfully') { throw "$result" }
        $bundle = (Get-Content AppScope/app.json5 -Raw | ConvertFrom-Json).app.bundleName
        $started = hdc shell aa start -a EntryAbility -b $bundle
        if ($LASTEXITCODE -or ($started -join ' ') -notmatch 'start ability successfully') { throw "$started" }
        Write-Output $started
    }
} finally {
    $env:Path = $previousPath
    $env:JAVA_HOME = $previousJava
    $env:DEVECO_SDK_HOME = $previousSdk
    Pop-Location
}
