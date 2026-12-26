param([ValidateSet("all","java","rust")] [string]$Edition="all")
$ErrorActionPreference="Stop"
function Assert-Success([string]$Step) {
    if ($LASTEXITCODE -ne 0) { throw "Failed at $Step ($LASTEXITCODE)" }
}
function Get-Artifact([string]$Coordinate,[string]$Hash,[string]$File) {
    if (!(Test-Path -LiteralPath $File)) {
        Invoke-WebRequest -Uri "https://repo.maven.apache.org/maven2/$Coordinate" -OutFile $File -UseBasicParsing
    }
    if ((Get-FileHash -LiteralPath $File -Algorithm SHA256).Hash -ne $Hash) {throw "Unexpected SHA256 for $File"}
}
function Build-Java {
    New-Item -ItemType Directory -Path lib,l4j,build -Force | Out-Null
    Get-Artifact 'com/formdev/flatlaf/3.6.2/flatlaf-3.6.2.jar' '32c79dee6d51341a3f8603598415841b4461fe535de2c34bcc8ee40e91e72267' 'lib/flatlaf.jar'
    $tools = @{
      'net/sf/launch4j/launch4j/3.50/launch4j-3.50-core.jar' = 'd94f1e4f6d1f1e197d12ceefa70a2def938ccf16e283e9a3c740a66ff586bd6f'
      'net/sf/launch4j/launch4j/3.50/launch4j-3.50-workdir-win32.jar' = '8bf47901a201211e46c6785809861bd255d4f9b3f98e9103474a3501f7c58b14'
      'commons-beanutils/commons-beanutils/1.9.4/commons-beanutils-1.9.4.jar' = '7d938c81789028045c08c065e94be75fc280527620d5bd62b519d5838532368a'
      'commons-logging/commons-logging/1.2/commons-logging-1.2.jar' = 'daddea1ea0be0f56978ab3006b8ac92834afeefbd9b7e4e6316fca57df0fa636'
      'com/thoughtworks/xstream/xstream/1.4.21/xstream-1.4.21.jar' = 'f56586f3de59ae2a49430acbc9f27942b8c5cebec9245c869fae7136733333ec'
      'io/github/x-stream/mxparser/1.2.2/mxparser-1.2.2.jar' = 'aeeee23a3303d811bca8790ea7f25b534314861c03cff36dafdcc2180969eb97'
      'xmlpull/xmlpull/1.1.3.1/xmlpull-1.1.3.1.jar' = '34e08ee62116071cbb69c0ed70d15a7a5b208d62798c59f2120bb8929324cb63'
      'org/apache/ant/ant/1.10.15/ant-1.10.15.jar' = '763acda4a69588c9ea8817a952851ff0c2fc4bffa1d081c2565dc407f29d5794'
    }
    foreach ($k in $tools.Keys) {Get-Artifact $k $tools[$k] ("l4j/"+(Split-Path -Leaf $k))}
    Push-Location l4j
    try {
        jar xf launch4j-3.50-workdir-win32.jar
        Assert-Success 'extracting Launch4j'
        Copy-Item -LiteralPath launch4j-3.50-core.jar -Destination launch4j-3.50-workdir-win32/launch4j.jar -Force
    } finally { Pop-Location }
    javac --release 21 -encoding UTF-8 -cp lib/flatlaf.jar -d build src/*.java
    Assert-Success 'javac'
    javac --release 21 -encoding UTF-8 -cp "build;lib/flatlaf.jar" -d test test/*.java
    Assert-Success 'compiling tests'
    java '-Djava.awt.headless=true' -cp "test;build;lib/flatlaf.jar" Pack
    Assert-Success 'packaging jar'
    java -cp "l4j/launch4j-3.50-workdir-win32/launch4j.jar;l4j/*" net.sf.launch4j.Main launch.xml
    Assert-Success 'packaging exe'
    java '-Djava.awt.headless=true' -cp "Local2FA-Java.exe;test" GuiTest
    Assert-Success 'Java tests'
    Copy-Item -LiteralPath Local2FA-Java.exe -Destination ../dist/ -Force
}
function Build-Rust {
    cargo test --locked
    Assert-Success 'Rust tests'
    if ((Get-Command windres.exe -ErrorAction SilentlyContinue) -and ((rustc -vV) -match 'host: x86_64-pc-windows-gnu')) {
        $extra=@()
        if ($env:LOCAL2FA_RC_PREPROCESSOR) { $extra=@("--preprocessor=$env:LOCAL2FA_RC_PREPROCESSOR") }
        windres.exe @extra -i app.rc -O coff -o target/icon.o
        Assert-Success 'generating resources'
        cargo rustc --locked --release -- -C "link-arg=$((Resolve-Path target/icon.o).Path)"
    } elseif (Get-Command rc.exe -ErrorAction SilentlyContinue) {
        rc.exe /nologo /fotarget/app.res app.rc
        Assert-Success 'generating resources'
        cargo rustc --locked --release -- -C "link-arg=$((Resolve-Path target/app.res).Path)"
    } else { cargo build --locked --release }
    Assert-Success 'building Rust exe'
    Copy-Item -LiteralPath target/release/local2fa.exe -Destination ../dist/Local2FA-Rust.exe -Force
}
Push-Location $PSScriptRoot
$prior=$env:LOCAL2FA_FIXTURES
try {
    New-Item -ItemType Directory -Path dist -Force | Out-Null
    if ($Edition -ne "rust") {
        Push-Location java
        try { Build-Java } finally { Pop-Location }
    }
    if ($Edition -ne "java") {
        Push-Location rust
        try { Build-Rust } finally { Pop-Location }
    }
    if ($Edition -eq "all") {
        $env:LOCAL2FA_FIXTURES=Join-Path $PSScriptRoot ("test-runs/"+[guid]::NewGuid())
        New-Item -ItemType Directory -Path $env:LOCAL2FA_FIXTURES -Force | Out-Null
        java -cp "java/local2fa.jar;java/test" Interop write "$env:LOCAL2FA_FIXTURES/from-java.2fav"
        Assert-Success 'Java vault creation'
        cargo test --manifest-path rust/Cargo.toml --locked java_roundtrip -- --ignored
        Assert-Success 'Rust roundtrip'
        java -cp "java/local2fa.jar;java/test" Interop read "$env:LOCAL2FA_FIXTURES/from-rust.2fav"
        Assert-Success 'Java vault read'
    }
    Get-ChildItem -LiteralPath dist -Filter *.exe | Select-Object Name,Length
} finally {
    $env:LOCAL2FA_FIXTURES=$prior
    Pop-Location
}
