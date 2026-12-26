
param(
    [int]$Port = 19000
)

$ErrorActionPreference = "Stop"

function Test-SensorAuth {
    param(
        [string]$TestName,
        [string]$SensorId,
        [string]$Token,
        [string]$ExpectedType
    )

    $client = New-Object System.Net.Sockets.TcpClient

    try {
        $client.ReceiveTimeout = 3000
        $client.SendTimeout = 3000
        $client.Connect("127.0.0.1", $Port)

        $stream = $client.GetStream()

        $message = @{
            v = 1
            type = "AUTH"
            id = "1"
            ts = [DateTime]::UtcNow.ToString(
                "yyyy-MM-ddTHH:mm:ssZ"
            )
            payload = @{
                sensorId = $SensorId
                token = $Token
            }
        } | ConvertTo-Json -Compress -Depth 5

        $bytes = [System.Text.Encoding]::UTF8.GetBytes(
            $message + "`n"
        )

        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush()

        $reader = [System.IO.StreamReader]::new(
            $stream,
            [System.Text.Encoding]::UTF8
        )

        $response = $reader.ReadLine()

        if ($null -eq $response) {
            throw "Server closed without response"
        }

        $json = $response | ConvertFrom-Json

        if ($json.type -ne $ExpectedType) {
            throw "FAIL: $TestName - Unexpected response type"
        }

        if ($json.payload.refId -ne "1") {
            throw "FAIL: $TestName - Invalid refId"
        }

        if ($ExpectedType -eq "AUTH_ACK") {
            if (
                $json.payload.status -ne "OK" -or
                $json.payload.heartbeatIntervalMs -ne 10000 -or
                $json.payload.sessionTimeoutMs -ne 30000
            ) {
                throw "FAIL: $TestName - Invalid AUTH_ACK payload"
            }
        }

        if ($ExpectedType -eq "ERROR") {
            if (
                $json.payload.code -ne "AUTH_FAILED" -or
                $json.payload.fatal -ne $true
            ) {
                throw "FAIL: $TestName - Invalid AUTH_FAILED response"
            }

            if ($null -ne $reader.ReadLine()) {
                throw "FAIL: $TestName - Connection not closed"
            }
        }

        Write-Host "PASS: $TestName" -ForegroundColor Green
    }
    finally {
        $client.Dispose()
    }
}

Test-SensorAuth "Valid authentication" "S-001" `
    "demo-token-s001" "AUTH_ACK"

Test-SensorAuth "Invalid token" "S-001" `
    "wrong-token" "ERROR"

Test-SensorAuth "Unknown sensor" "S-999" `
    "test-token" "ERROR"

Write-Host "`n3/3 automated authentication tests passed." `
    -ForegroundColor Green
