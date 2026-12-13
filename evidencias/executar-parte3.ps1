param(
    [int]$Compras = 120,
    [int]$Concorrencia = 4,
    [double]$FaultFlightP = 0.20,
    [int]$FaultFlightTtl = 2,
    [double]$FaultSellP = 0.15,
    [int]$FaultSellTtl = 2,
    [double]$FaultConvertP = 0.20,
    [int]$FaultConvertTtl = 0,
    [double]$FaultBonusP = 0.25,
    [int]$FaultBonusTtl = 3
)

$ErrorActionPreference = "Continue"
$OutDir = "evidencias"
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

New-Item -ItemType Directory -Force -Path "$env:TEMP\p3-evidencias" | Out-Null
Copy-Item -Force "$OutDir\*" "$env:TEMP\p3-evidencias\" -ErrorAction SilentlyContinue
Remove-Item -Force "$OutDir\*" -ErrorAction SilentlyContinue
git checkout -q main
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Copy-Item -Force "$env:TEMP\p3-evidencias\*" "$OutDir\" -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force "$env:TEMP\p3-evidencias" -ErrorAction SilentlyContinue
Copy-Item .\docker-compose.yml .\docker-compose.parte3.yml -Force

$Voos = @("IMD100", "IMD200", "IMD300")
$Dias = @("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04", "2026-12-05", "2026-12-06", "2026-12-07")

function Set-Falhas {
    param([bool]$Ativar)
    if ($Ativar) {
        $env:FAULT_FLIGHT_P = "$FaultFlightP"
        $env:FAULT_FLIGHT_TTL_SEC = "$FaultFlightTtl"
        $env:FAULT_SELL_P = "$FaultSellP"
        $env:FAULT_SELL_TTL_SEC = "$FaultSellTtl"
        $env:FAULT_CONVERT_P = "$FaultConvertP"
        $env:FAULT_CONVERT_TTL_SEC = "$FaultConvertTtl"
        $env:FAULT_BONUS_P = "$FaultBonusP"
        $env:FAULT_BONUS_TTL_SEC = "$FaultBonusTtl"
    } else {
        $env:FAULT_FLIGHT_P = "0"; $env:FAULT_FLIGHT_TTL_SEC = "0"
        $env:FAULT_SELL_P = "0"; $env:FAULT_SELL_TTL_SEC = "0"
        $env:FAULT_CONVERT_P = "0"; $env:FAULT_CONVERT_TTL_SEC = "0"
        $env:FAULT_BONUS_P = "0"; $env:FAULT_BONUS_TTL_SEC = "0"
    }
}

function Executar-Experimento {
    param([string]$Tag, [string]$Prefixo)

    $User = "p3-$Prefixo-$([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())"
    Write-Host "`n==================================================================" -ForegroundColor Cyan
    Write-Host " EXECUTANDO: $Tag | Compras=$Compras | Concorrencia=$Concorrencia" -ForegroundColor Cyan
    Write-Host " Falhas: FLIGHT(p=$FaultFlightP,ttl=$FaultFlightTtl) SELL(p=$FaultSellP,ttl=$FaultSellTtl) CONVERT(p=$FaultConvertP) BONUS(p=$FaultBonusP,ttl=$FaultBonusTtl)"
    Write-Host "==================================================================" -ForegroundColor Cyan

    git checkout -q $Tag
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    Set-Falhas -Ativar $true
    docker compose -f docker-compose.parte3.yml down -v --remove-orphans 2>$null | Out-Null
    docker compose -f docker-compose.parte3.yml up -d --build --wait 2>$null | Out-Null

    $pool = [runspacefactory]::CreateRunspacePool(1, $Concorrencia)
    $pool.Open()
    $jobs = @()

    $workerScript = {
        param($idx, $prefixo, $voo, $dia, $user)
        Start-Sleep -Milliseconds (($idx % 4) * 80)
        $cid = "$prefixo-$idx"
        $body = "{`"flight`":`"$voo`",`"day`":`"$dia`",`"user`":`"$user`"}"
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            $resp = Invoke-WebRequest -Uri "http://localhost:8080/buyTicket" -Method Post `
                -ContentType "application/json" -Headers @{ "X-Correlation-Id" = $cid } `
                -Body $body -TimeoutSec 25 -UseBasicParsing
            $sw.Stop()
            $json = $resp.Content | ConvertFrom-Json
            return [PSCustomObject]@{
                Idx = $idx; Cid = $cid; Voo = $voo; Dia = $dia
                Status = [int]$resp.StatusCode; TempoMs = [math]::Round($sw.Elapsed.TotalMilliseconds, 1)
                ValueBRL = "$($json.valueBRL)"; Rate = "$($json.rate)"
                Bonus = [int]$json.bonus; Degraded = [bool]$json.degraded; Erro = ""
            }
        } catch {
            $sw.Stop()
            $code = 0
            if ($_.Exception.Response) {
                $code = [int]$_.Exception.Response.StatusCode
            }
            return [PSCustomObject]@{
                Idx = $idx; Cid = $cid; Voo = $voo; Dia = $dia
                Status = $code; TempoMs = [math]::Round($sw.Elapsed.TotalMilliseconds, 1)
                ValueBRL = "0"; Rate = "0"; Bonus = 0; Degraded = $false
                Erro = ($_.Exception.Message -split "`n")[0]
            }
        }
    }

    for ($i = 1; $i -le $Compras; $i++) {
        $voo = $Voos[($i - 1) % $Voos.Count]
        $dia = $Dias[[math]::Floor(($i - 1) / $Voos.Count) % $Dias.Count]
        $ps = [powershell]::Create().AddScript($workerScript).AddArgument($i).AddArgument($Prefixo).AddArgument($voo).AddArgument($dia).AddArgument($User)
        $ps.RunspacePool = $pool
        $jobs += [PSCustomObject]@{ Pipe = $ps; Handle = $ps.BeginInvoke() }
        if ($i % $Concorrencia -eq 0) { Start-Sleep -Milliseconds 350 }
    }

    $resultados = @()
    $concluidos = 0
    foreach ($j in $jobs) {
        $res = $j.Pipe.EndInvoke($j.Handle)
        $j.Pipe.Dispose()
        $resultados += $res
        $concluidos++
        if ($concluidos % 20 -eq 0 -or $concluidos -eq $Compras) {
            Write-Host ("  Progresso: {0}/{1} requisicoes finalizadas..." -f $concluidos, $Compras)
        }
    }
    $pool.Close()
    $pool.Dispose()

    $resultados = $resultados | Sort-Object Idx
    $resultados | Export-Csv -Path "$OutDir\$Prefixo-requisicoes.csv" -NoTypeInformation -Encoding UTF8

    if ($Tag -eq "FAULT-TOLERANT") {
        try {
            (Invoke-WebRequest -Uri "http://localhost:8080/status" -UseBasicParsing).Content | Set-Content "$OutDir\ft-status-pos-carga.json" -Encoding UTF8
        } catch {}
    }

    Write-Host "  Aguardando 15s para TTL das falhas expirar e BonusOutbox drenar pendencias..."
    Start-Sleep -Seconds 15

    # 1. Estoque consumido no AirlinesHub (sem recriar container)
    $assentosConsumidos = 0
    foreach ($v in $Voos) {
        foreach ($d in $Dias) {
            $rawFlight = docker compose -f docker-compose.parte3.yml exec -T airlineshub curl -s "http://localhost:8080/flight?flight=$v&day=$d"
            if ($rawFlight) {
                try {
                    $fJson = $rawFlight | ConvertFrom-Json
                    if ($null -ne $fJson.seatsAvailable) {
                        $assentosConsumidos += (20 - [int]$fJson.seatsAvailable)
                    }
                } catch {}
            }
        }
    }

    # 2. Leitura direta de /sales dentro do container imdtravel (suporta JSON array ou JSONL)
    $rawSales = docker compose -f docker-compose.parte3.yml exec -T imdtravel curl -s "http://localhost:8080/sales"
    $sales = @()
    if ($rawSales) {
        $parsed = $rawSales | ConvertFrom-Json
        $lista = if ($parsed -is [array]) { $parsed } elseif ($parsed.sales) { @($parsed.sales) } else { @($parsed) }
        $sales = @($lista | Where-Object { $_.user -eq $User })
    }
    $vendasGravadas = $sales.Count

    $vendasInvalidas = @($sales | Where-Object {
        try {
            if ($null -eq $_.rate -or $_.rate -is [array] -or $_.rate -is [pscustomobject]) { return $true }
            if ($null -eq $_.valueBRL -or $_.valueBRL -is [array] -or $_.valueBRL -is [pscustomobject]) { return $true }
            $r = [double]$_.rate
            $val = [double]$_.valueBRL
            [double]::IsNaN($r) -or [double]::IsInfinity($r) -or $r -lt 5.0 -or $r -gt 6.0 -or $val -le 0
        } catch {
            $true
        }
    }).Count

    # 3. Bonus devidos pelas compras concluidas (201)
    $bonusDevidos = 0
    foreach ($r201 in ($resultados | Where-Object { $_.Status -eq 201 })) {
        $bonusDevidos += [int]$r201.Bonus
    }

    # 4. Pontos creditados no Fidelity (sem recriar container)
    $rawPoints = docker compose -f docker-compose.parte3.yml exec -T fidelity curl -s "http://localhost:8080/points?user=$User"
    $bonusCreditados = 0
    if ($rawPoints) {
        try {
            $pJson = $rawPoints | ConvertFrom-Json
            if ($null -ne $pJson.totalPoints) { $bonusCreditados = [int]$pJson.totalPoints }
            elseif ($null -ne $pJson.points) { $bonusCreditados = [int]$pJson.points }
        } catch {}
    }

    $ok201 = @($resultados | Where-Object { $_.Status -eq 201 }).Count
    $c409  = @($resultados | Where-Object { $_.Status -eq 409 }).Count
    $c500  = @($resultados | Where-Object { $_.Status -eq 500 }).Count
    $c502  = @($resultados | Where-Object { $_.Status -eq 502 }).Count
    $c503  = @($resultados | Where-Object { $_.Status -eq 503 }).Count
    $c504  = @($resultados | Where-Object { $_.Status -eq 504 }).Count
    $c000  = @($resultados | Where-Object { $_.Status -eq 0 }).Count
    $acimaPrazo = @($resultados | Where-Object { $_.TempoMs -gt 8000 }).Count

    $tempos = @($resultados | ForEach-Object { [double]$_.TempoMs } | Sort-Object)
    $mediaMs = [math]::Round(($tempos | Measure-Object -Average).Average, 1)
    $p95Idx = [math]::Ceiling(0.95 * $tempos.Count) - 1
    $p95Ms = $tempos[[math]::Max(0, $p95Idx)]
    $maxMs = $tempos[$tempos.Count - 1]
    $assentosSemVenda = $assentosConsumidos - $vendasGravadas

    docker compose -f docker-compose.parte3.yml logs --no-log-prefix | Set-Content "$OutDir\$Prefixo-logs-completos.txt" -Encoding UTF8

    $metricas = [PSCustomObject]@{
        Tag = $Tag
        Tentadas = $Compras
        Concluidas201 = $ok201
        Codigos = "409=$c409, 500=$c500, 502=$c502, 503=$c503, 504=$c504, sem_resp=$c000"
        MedioMs = $mediaMs
        P95Ms = $p95Ms
        MaxMs = $maxMs
        AcimaPrazo8s = $acimaPrazo
        VendasInvalidas = $vendasInvalidas
        AssentosSemVenda = $assentosSemVenda
        AssentosHub = $assentosConsumidos
        VendasSalvas = $vendasGravadas
        BonusDevidos = $bonusDevidos
        BonusCreditados = $bonusCreditados
    }

    $resumoTxt = @(
        "=== RESUMO $Tag ==="
        "Compras tentadas:                   $Compras"
        "Compras concluidas (201):           $ok201"
        "Respostas por codigo:               409=$c409 | 500=$c500 | 502=$c502 | 503=$c503 | 504=$c504 | sem_resposta=$c000"
        "Tempo de resposta (medio/p95/max):  ${mediaMs}ms / ${p95Ms}ms / ${maxMs}ms"
        "Compras acima do prazo (>8000ms):   $acimaPrazo"
        "Vendas com valor invalido (/sales): $vendasInvalidas"
        "Assentos consumidos sem venda:      $assentosSemVenda (Hub=$assentosConsumidos vs /sales=$vendasGravadas)"
        "Bonus devidos x creditados:         $bonusDevidos x $bonusCreditados"
    )
    $resumoTxt | Tee-Object -FilePath "$OutDir\$Prefixo-resumo.txt"
    return $metricas
}

$mBase = Executar-Experimento -Tag "BASELINE" -Prefixo "baseline"
$mFt   = Executar-Experimento -Tag "FAULT-TOLERANT" -Prefixo "ft"

$logsFt = Get-Content "$OutDir\ft-logs-completos.txt"
$evidenciasMecanismos = @(
    "=== EVIDENCIAS DOS MECANISMOS EM ACAO (FAULT-TOLERANT) ==="
    ""
    "--- 1. Falha de Tempo (Timeout GET /flight + FlightCache / CircuitBreaker) ---"
    ($logsFt | Select-String -Pattern '"event":"flight\.fallback"' | Select-Object -First 8)
    ""
    "--- 2. Falha de Omissao (POST /sell + ID Deterministico + Reconciliacao) ---"
    ($logsFt | Select-String -Pattern '"event":"sell\.omission_recovered"' | Select-Object -First 8)
    ""
    "--- 3. Falha de Resposta (Validacao GET /convert + ExchangeCache / CircuitBreaker) ---"
    ($logsFt | Select-String -Pattern '"event":"exchange\.fallback"|Corrupted|breaker":"exchange"' | Select-Object -First 8)
    ""
    "--- 4. Falha de Crash (POST /bonus + BonusOutbox + Reconciliacao Assincrona) ---"
    ($logsFt | Select-String -Pattern '"event":"fidelity\.(queued|recovered)"' | Select-Object -First 10)
    ""
    "--- 5. Transicoes de Estado dos Circuit Breakers ---"
    ($logsFt | Select-String -Pattern '"event":"circuit_breaker\.transition"' | Select-Object -First 12)
)
$evidenciasMecanismos | Set-Content "$OutDir\ft-evidencias-mecanismos.txt" -Encoding UTF8

$tabelaMd = @(
    "# Comparacao Oficial - Parte 3 (BASELINE vs FAULT-TOLERANT)"
    ""
    "- **Carga:** $Compras compras ($Concorrencia simultaneas) distribuidas em 3 voos x 7 dias"
    "- **Falhas simultaneas:** ``FAULT_FLIGHT_P=$FaultFlightP`` (ttl=${FaultFlightTtl}s), ``FAULT_SELL_P=$FaultSellP`` (ttl=${FaultSellTtl}s), ``FAULT_CONVERT_P=$FaultConvertP`` (ttl=${FaultConvertTtl}s), ``FAULT_BONUS_P=$FaultBonusP`` (ttl=${FaultBonusTtl}s)"
    ""
    "| Medida | BASELINE | FAULT-TOLERANT |"
    "| :--- | :---: | :---: |"
    "| Compras tentadas | $($mBase.Tentadas) | $($mFt.Tentadas) |"
    "| Compras concluidas (201) | $($mBase.Concluidas201) | $($mFt.Concluidas201) |"
    "| Respostas por codigo | $($mBase.Codigos) | $($mFt.Codigos) |"
    "| Tempo de resposta: medio / p95 / max | $($mBase.MedioMs)ms / $($mBase.P95Ms)ms / $($mBase.MaxMs)ms | $($mFt.MedioMs)ms / $($mFt.P95Ms)ms / $($mFt.MaxMs)ms |"
    "| Compras que passaram do prazo total (>8s) | $($mBase.AcimaPrazo8s) | $($mFt.AcimaPrazo8s) |"
    "| Vendas com valor invalido em /sales | $($mBase.VendasInvalidas) | $($mFt.VendasInvalidas) |"
    "| Assentos consumidos sem venda registrada | $($mBase.AssentosSemVenda) ($($mBase.AssentosHub) vs $($mBase.VendasSalvas)) | $($mFt.AssentosSemVenda) ($($mFt.AssentosHub) vs $($mFt.VendasSalvas)) |"
    "| Bonus devidos x bonus creditados | $($mBase.BonusDevidos) x $($mBase.BonusCreditados) | $($mFt.BonusDevidos) x $($mFt.BonusCreditados) |"
)
$tabelaMd | Tee-Object -FilePath "$OutDir\tabela-comparacao.md"

New-Item -ItemType Directory -Force -Path "$env:TEMP\p3-evidencias" | Out-Null
Copy-Item -Force "$OutDir\*" "$env:TEMP\p3-evidencias\" -ErrorAction SilentlyContinue
Remove-Item -Force "$OutDir\*" -ErrorAction SilentlyContinue
git checkout -q main
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Copy-Item -Force "$env:TEMP\p3-evidencias\*" "$OutDir\" -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force "$env:TEMP\p3-evidencias" -ErrorAction SilentlyContinue
Set-Falhas -Ativar $false
docker compose -f docker-compose.parte3.yml down -v 2>$null | Out-Null
Remove-Item .\docker-compose.parte3.yml -ErrorAction SilentlyContinue
Write-Host "`nConcluido! Todos os arquivos foram salvos em .\$OutDir\" -ForegroundColor Green
