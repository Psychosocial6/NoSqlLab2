[CmdletBinding()]
param([ValidateRange(10, 600)][int]$WaitSeconds = 120)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$nodes = @('scylla-dev', 'scylla-node2', 'scylla-node3')

function Invoke-Docker([string[]]$Arguments) {
    $result = & docker @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed: docker $($Arguments -join ' ')" }
    $result
}

function Test-GraphKeyspace {
    $query = "SELECT JSON replication FROM system_schema.keyspaces WHERE keyspace_name = 'access_graph';"
    $replication = Invoke-Docker @('exec', $nodes[0], 'cqlsh', '-e', $query) |
        Where-Object { $_.TrimStart().StartsWith('{') } | Select-Object -First 1
    if (-not $replication) { return $false }

    $settings = ($replication | ConvertFrom-Json).replication
    if ($settings.class -notmatch '(^|\.)NetworkTopologyStrategy$' -or $settings.datacenter1 -ne '3') {
        throw 'The access_graph keyspace must use NetworkTopologyStrategy with RF=3 in datacenter1.'
    }
    return $true
}

$addresses = foreach ($node in $nodes) {
    $address = Invoke-Docker @('inspect', '-f', '{{.NetworkSettings.Networks.bridge.IPAddress}}', $node)
    if ([string]::IsNullOrWhiteSpace($address)) {
        throw "Start the ScyllaDB cluster before starting JanusGraph. No bridge address for $node."
    }
    $address.Trim()
}
$status = (Invoke-Docker @('exec', $nodes[0], 'nodetool', 'status')) -join "`n"
$ready = [regex]::Matches($status, '(?m)^UN[ \t]+(\S+)') | ForEach-Object { $_.Groups[1].Value }
if (@($addresses | Where-Object { $_ -notin $ready }).Count -gt 0 -or
    $status -notmatch '(?m)^Datacenter:\s+datacenter1\s*$') {
    throw 'JanusGraph expects the three lab ScyllaDB nodes to be UN in datacenter1.'
}

# Check an existing keyspace before the Java extension can modify its graph schema.
[void](Test-GraphKeyspace)

$projectDir = Split-Path $PSScriptRoot -Parent
$configDir = Join-Path $PSScriptRoot 'janusgraph'
$generatedDir = Join-Path $projectDir 'target\janusgraph'
New-Item -ItemType Directory -Path $generatedDir -Force | Out-Null
$buildFile = Join-Path $configDir 'pom.xml'
& (Join-Path $projectDir 'mvnw.cmd') -B -f $buildFile package
if ($LASTEXITCODE -ne 0) { throw 'Failed to build the JanusGraph server extension.' }

$template = Get-Content -LiteralPath (Join-Path $configDir 'janusgraph.properties') -Raw
$propertiesFile = Join-Path $generatedDir 'janusgraph.properties'
$hostsConfiguration = ($addresses | ForEach-Object { "storage.hostname=$_" }) -join "`n"
Set-Content -LiteralPath $propertiesFile -Value ($template.Replace('@SCYLLA_HOSTS@', $hostsConfiguration)) -Encoding ascii
$previousProperties = $env:JANUSGRAPH_PROPERTIES_FILE
$previousJar = $env:JANUSGRAPH_SERVER_JAR
try {
    $env:JANUSGRAPH_PROPERTIES_FILE = $propertiesFile
    $env:JANUSGRAPH_SERVER_JAR = Join-Path $generatedDir 'server\graph-server.jar'
    Invoke-Docker @('compose', '-p', 'nosqllab-graph', '-f', (Join-Path $configDir 'compose.yaml'), 'up', '-d', '--force-recreate')
} finally {
    $env:JANUSGRAPH_PROPERTIES_FILE = $previousProperties
    $env:JANUSGRAPH_SERVER_JAR = $previousJar
}

$deadline = (Get-Date).AddSeconds($WaitSeconds)
$response = $null
do {
    try {
        $response = Invoke-RestMethod -Uri 'http://127.0.0.1:8182/health' -TimeoutSec 5
        if ($response.status -eq 'ready') { break }
    } catch {
        Start-Sleep -Seconds 2
    }
} while ((Get-Date) -lt $deadline)
if ($response.status -ne 'ready') {
    throw 'Gremlin Server did not become ready. Check docker logs nosqllab-graph-janusgraph-1.'
}

if (-not (Test-GraphKeyspace)) {
    throw 'JanusGraph did not create the access_graph keyspace.'
}

Write-Host 'JanusGraph is ready on 127.0.0.1:8182. Graph: g. Keyspace: access_graph (RF=3).'
