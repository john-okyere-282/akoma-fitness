# Proves the capacity rule holds when two people book the LAST spot at the same moment.
# Usage (from repo root):
#   powershell -File tools/concurrency_test.ps1 -Port 5433 -User postgres
# It creates a scratch database "akoma_conc", loads only the schema, and drops it afterwards.
param(
    [string]$Psql = 'psql',
    [string]$HostName = 'localhost',
    [int]$Port = 5432,
    [string]$User = 'postgres'
)
$ErrorActionPreference = 'Stop'
if (-not (Get-Command $Psql -ErrorAction SilentlyContinue)) {
    throw "psql not found. Add the PostgreSQL bin folder to PATH or pass -Psql <full path to psql>."
}
$base = @('-U', $User, '-h', $HostName, '-p', $Port, '-X', '-q')

& $Psql @base -d postgres -c 'DROP DATABASE IF EXISTS akoma_conc' -c 'CREATE DATABASE akoma_conc' | Out-Null
& $Psql @base -d akoma_conc -v ON_ERROR_STOP=1 -f sql\01_schema.sql | Out-Null
& $Psql @base -d akoma_conc -v ON_ERROR_STOP=1 -c @"
INSERT INTO member (full_name, email, phone, joined_on) VALUES
  ('Person A', 'a@example.com', '0200000001', '2025-01-01'),
  ('Person B', 'b@example.com', '0200000002', '2025-01-01');
INSERT INTO trainer (full_name) VALUES ('Test T.');
INSERT INTO class_type (name) VALUES ('Test');
INSERT INTO class_session (class_type_id, trainer_id, starts_at, capacity) VALUES (1, 1, '2025-03-01 10:00', 1);
"@ | Out-Null

# Each person books session 1 inside a transaction that stays open for 3 seconds before committing.
# Person B starts 1 second after person A, while A's transaction is still open.
function Start-Booking($memberId) {
    Start-Job -ArgumentList $Psql, $base, $memberId -ScriptBlock {
        param($Psql, $base, $memberId)
        $sql = "BEGIN; INSERT INTO booking (member_id, session_id) VALUES ($memberId, 1); SELECT pg_sleep(3); COMMIT;"
        $out = & $Psql @base -d akoma_conc -c $sql 2>&1 | Out-String
        [pscustomobject]@{ MemberId = $memberId; Output = $out.Trim() }
    }
}
$a = Start-Booking 1
Start-Sleep -Seconds 1
$b = Start-Booking 2
$results = Receive-Job -Job $a, $b -Wait

$results | ForEach-Object { "Person $($_.MemberId): " + (($_.Output -split "`n" | Where-Object { $_ -match 'ERROR|INSERT|COMMIT' }) -join ' | ') }
$count = & $Psql @base -d akoma_conc -t -A -c "SELECT count(*) FROM booking WHERE session_id = 1 AND status = 'BOOKED'"
"Bookings held in the 1-seat session: $count (expected 1)"
& $Psql @base -d postgres -c 'DROP DATABASE akoma_conc' | Out-Null
if ([int]$count -ne 1) { 'FAIL'; exit 1 } else { 'PASS: only one of the two simultaneous bookings was accepted' }
