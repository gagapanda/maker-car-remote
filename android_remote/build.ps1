param(
  [Parameter(Mandatory)][string]$SdkPath,
  [Parameter(Mandatory)][string]$JavaPath,
  [string]$OutputPath = (Join-Path $PSScriptRoot 'maker-car-remote.apk')
)
$ErrorActionPreference = 'Stop'
$SdkPath = (Resolve-Path -LiteralPath $SdkPath).Path
$JavaPath = (Resolve-Path -LiteralPath $JavaPath).Path
$tools = Join-Path $SdkPath 'build-tools\35.0.0'
if (-not (Test-Path -LiteralPath $tools)) { $tools = Join-Path $SdkPath 'android-15' }
$platform = Join-Path $SdkPath 'platforms\android-35\android.jar'
if (-not (Test-Path -LiteralPath $platform)) { $platform = Join-Path $SdkPath 'android-35\android.jar' }
$build = Join-Path $PSScriptRoot '.build'
$classes = Join-Path $build 'classes'
$dex = Join-Path $build 'dex'
$keystore = Join-Path $build 'local-debug.keystore'
New-Item -ItemType Directory -Force -Path $classes,$dex | Out-Null

function Run-Tool([string]$path, [string[]]$arguments) {
  & $path @arguments
  if ($LASTEXITCODE -ne 0) { throw "$(Split-Path -Leaf $path) exited with code $LASTEXITCODE" }
}

$java = Join-Path $JavaPath 'bin\java.exe'
$aapt = Join-Path $tools 'aapt2.exe'
$flat = Join-Path $build 'resources.zip'
$unsigned = Join-Path $build 'unsigned.apk'
$aligned = Join-Path $build 'aligned.apk'
Push-Location -LiteralPath $PSScriptRoot
try {
  $platformRelative = Resolve-Path -LiteralPath $platform -Relative
  Run-Tool $aapt @('compile','--dir','res','-o','.build/resources.zip')
  Run-Tool $aapt @('link','-I',$platformRelative,'--manifest','AndroidManifest.xml','-o','.build/unsigned.apk','.build/resources.zip')
} finally { Pop-Location }
$sources = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src') -Filter '*.java' -File -Recurse | ForEach-Object FullName)
Run-Tool (Join-Path $JavaPath 'bin\javac.exe') (@('-encoding','UTF-8','--release','8','-classpath',$platform,'-d',$classes) + $sources)
$classFiles = @(Get-ChildItem -LiteralPath $classes -Filter '*.class' -File -Recurse | ForEach-Object FullName)
Run-Tool $java (@('-cp',(Join-Path $tools 'lib\d8.jar'),'com.android.tools.r8.D8','--lib',$platform,'--min-api','23','--output',$dex) + $classFiles)

Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::Open($unsigned,[IO.Compression.ZipArchiveMode]::Update)
try {
  [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,(Join-Path $dex 'classes.dex'),'classes.dex') | Out-Null
} finally { $archive.Dispose() }
Push-Location -LiteralPath $PSScriptRoot
try {
  Run-Tool (Join-Path $tools 'zipalign.exe') @('-f','4','.build/unsigned.apk','.build/aligned.apk')
} finally { Pop-Location }
if (-not (Test-Path -LiteralPath $keystore)) {
  Run-Tool (Join-Path $JavaPath 'bin\keytool.exe') @('-genkeypair','-keystore',$keystore,'-storepass','android','-keypass','android','-alias','androiddebugkey','-keyalg','RSA','-keysize','2048','-validity','10000','-dname','CN=Android Debug,O=Android,C=US')
}
$signer = Join-Path $tools 'lib\apksigner.jar'
Run-Tool $java @('-jar',$signer,'sign','--ks',$keystore,'--ks-pass','pass:android','--key-pass','pass:android','--v4-signing-enabled','false','--out',$OutputPath,$aligned)
Run-Tool $java @('-jar',$signer,'verify','--verbose',$OutputPath)
$outputDirectory = Split-Path -Parent $OutputPath
if ([string]::IsNullOrEmpty($outputDirectory)) { $outputDirectory = '.' }
Push-Location -LiteralPath $outputDirectory
try { Run-Tool $aapt @('dump','badging',(Split-Path -Leaf $OutputPath)) } finally { Pop-Location }
