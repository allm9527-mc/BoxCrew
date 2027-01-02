param(
 [string]$Instance = "$env:APPDATA\.minecraft\versions\26.1.2-Fabric_0.19.3",
 [string]$Jdk = "$env:APPDATA\.minecraft\runtime\java-runtime-epsilon",
 [string]$Out = "$PSScriptRoot\build",
 [switch]$Test,
 [ValidateRange(0,86400)][int]$StressSeconds = 0,
 [ValidateRange(0,100000)][int]$BulkOrders = 0,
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
$cp += @(Get-ChildItem -LiteralPath "$Instance\mods" -Filter '*.jar' | Where-Object Name -Match '(litematica-fabric|malilib-|modmenu-|fabric-carpet-|itemscroller-fabric-)' | ForEach-Object FullName)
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
$candidate = "$classes.jar"
& "$Jdk\bin\jar.exe" "-J-Djava.io.tmpdir=$Out" --create --file $candidate -C $classes . -C "$PSScriptRoot\resources" .
if ($LASTEXITCODE) {throw 'Packaging failed'}
& "$Jdk\bin\java.exe" "-Dfile.encoding=UTF-8" "$PSScriptRoot\checks\InteractionAudit.java" $candidate "$PSScriptRoot\checks\interaction-api.txt"
if ($LASTEXITCODE) { throw 'Interaction audit failed' }
if ($Test -or $StressSeconds -gt 0 -or $BulkOrders -gt 0) {
    $testFiles = @(Get-ChildItem "$PSScriptRoot\tests" -Recurse -Filter '*.java' | ForEach-Object FullName)
    $testPath = (@($classes,"$PSScriptRoot\resources")+$cp) -join ';'
    Invoke-BoxCrewCompiler $testFiles $classes $testPath
    Push-Location $Out
    try {
        & "$Jdk\bin\java.exe" '-Xmx768m' "-Dboxcrew.stressSeconds=$StressSeconds" "-Dboxcrew.bulkOrders=$BulkOrders" '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-ea' '-cp' $testPath boxcrew.Checks "$Instance\schematics"
        if ($LASTEXITCODE) {throw 'Tests failed'}
    } finally {Pop-Location}
}
$artifact = "$Out\boxcrew-0.10.0+26.1.2.jar"
Move-Item -LiteralPath $candidate -Destination $artifact -Force
Write-Output $artifact
