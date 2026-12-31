param(
 [string]$Instance = "$env:APPDATA\.minecraft\versions\26.1.2-Fabric_0.19.3",
 [string]$Jdk = "$env:APPDATA\.minecraft\runtime\java-runtime-epsilon",
 [string]$Out = "$PSScriptRoot\build",
 [switch]$Test,
 [string]$ExtraMods = ''
)
$ErrorActionPreference = 'Stop'
if (!(Test-Path -LiteralPath $Instance -PathType Container)) {
    throw 'Set -Instance to the Minecraft 26.1.2 Fabric instance directory inside .minecraft\versions.'
}
if (!(Test-Path -LiteralPath "$Jdk\bin\javac.exe" -PathType Leaf)) {
    throw 'Set -Jdk to your JDK 25 installation directory.'
}
$Instance = (Resolve-Path -LiteralPath $Instance).Path
$version = Split-Path $Instance -Leaf
$libRoot = Join-Path (Split-Path (Split-Path $Instance)) 'libraries'
$meta = Get-Content -LiteralPath "$Instance\$version.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$cp = @("$Instance\$version.jar")
foreach($lib in $meta.libraries) {
    $p = $lib.name.Split(':')
    if ($p.Length -ne 3) {continue}
    $path = "$libRoot\"+$p[0].Replace('.','\')+"\$($p[1])\$($p[2])\$($p[1])-$($p[2]).jar"
    if(Test-Path -LiteralPath $path){$cp += $path}
}
$cp += @(Get-ChildItem -LiteralPath "$Instance\.fabric\processedMods" -Filter 'fabric-*.jar' | ForEach-Object FullName)
$cp += @(Get-ChildItem -LiteralPath "$Instance\mods" -Filter '*.jar' | Where-Object Name -Match '(litematica-fabric|malilib-|modmenu-|fabric-carpet-)' | ForEach-Object FullName)
$modDirs=@("$Instance\mods")
if ($ExtraMods) { $modDirs += $ExtraMods }
foreach($modDir in $modDirs) {
    $cp += @(Get-ChildItem -LiteralPath $modDir -Filter '*.jar' | Where-Object Name -Match '(baritone-(api|unoptimized)-fabric|chesttracker-)' | ForEach-Object FullName)
}
$Out = [IO.Path]::GetFullPath($Out)
$classes = "$Out\bin-$([guid]::NewGuid().ToString('N').Substring(0,8))"
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$files = @(Get-ChildItem "$PSScriptRoot\src" -Recurse -Filter '*.java' | ForEach-Object FullName)
function Invoke-BoxCrewCompiler([string[]]$Sources,[string]$Target,[string]$Classpath) {
    $argList = @('-proc:none', '--release', '25','-encoding','UTF-8','-d',$Target,'-cp',$Classpath)+$Sources
    $lines = @($argList | ForEach-Object {'"'+$_.Replace('\','/')+'"'})
    [IO.File]::WriteAllLines("$Out\javac.args", $lines, [Text.UTF8Encoding]::new($false))
    & "$Jdk\bin\javac.exe" "-J-Dfile.encoding=UTF-8" "-J-Duser.language=en" "@$Out\javac.args"
    if ($LASTEXITCODE) {throw "Compilation failed ($LASTEXITCODE)"}
}
Invoke-BoxCrewCompiler $files $classes ($cp -join ';')
& "$Jdk\bin\jar.exe" "-J-Djava.io.tmpdir=$Out" --create --file "$Out\boxcrew-0.5.0+26.1.2.jar" -C $classes . -C "$PSScriptRoot\resources" .
if ($LASTEXITCODE) {throw 'Packaging failed'}
if ($Test) {
    # Regression guard for the former inventory mutation and direct block paths.
    foreach ($source in $files) {
        $sourceText = Get-Content -Raw -LiteralPath $source
        if ($sourceText -match '\.(setItem|setCount|setCarried|addItem|removeItem|grow|shrink|setBlock|destroyBlock|setPos|setDeltaMovement)\s*\(|\.set\s*\(\s*DataComponents\.CONTAINER\b') {
            throw "Direct mutation found in $source"
        }
        if ($sourceText -match '\.teleportTo\(' -and (Split-Path $source -Leaf) -ne 'BotPath.java') {
            throw "Unexpected teleport in $source"
        }
    }
    $testFiles = @(Get-ChildItem "$PSScriptRoot\tests" -Recurse -Filter '*.java' | ForEach-Object FullName)
    $testPath = (@($classes)+$cp) -join ';'
    Invoke-BoxCrewCompiler $testFiles $classes $testPath
    Push-Location $Out
    try {
        & "$Jdk\bin\java.exe" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-ea' '-cp' $testPath boxcrew.Checks "$Instance\schematics"
        if ($LASTEXITCODE) {throw 'Tests failed'}
    } finally {Pop-Location}
}
Write-Output "$Out\boxcrew-0.5.0+26.1.2.jar"
