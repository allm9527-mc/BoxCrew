param(
    [Parameter(Mandatory=$true)][string]$Instance,
    [string]$Jdk = "$env:APPDATA\.minecraft\runtime\java-runtime-epsilon",
    [switch]$Code
)
$ErrorActionPreference='Stop'
$instancePath=(Resolve-Path -LiteralPath $Instance).Path
$gameRoot=Split-Path (Split-Path $instancePath)
$java=(Resolve-Path -LiteralPath "$Jdk\bin\java.exe").Path
$jar=(Resolve-Path -LiteralPath "$instancePath\mods\boxcrew-0.10.0+26.1.2.jar").Path
$gson=(Resolve-Path -LiteralPath "$gameRoot\libraries\com\google\code\gson\gson\2.13.2\gson-2.13.2.jar").Path
$launchArgs=@('-XX:-UsePerfData','-Dfile.encoding=UTF-8','-cp',"$jar;$gson",'boxcrew.mcp.McpServer',$instancePath)
if ($Code) { $launchArgs+='--code' }
@{mcpServers=@{boxcrew=@{command=$java;args=$launchArgs}}} | ConvertTo-Json -Depth 6
