# Rebuilds a database from the SQL scripts and runs the constraint tests.
# Usage (repo root): powershell -File tools/rebuild_db.ps1 -Port 5433 -User postgres -Database akoma_fitness
# Set PGPASSWORD first if your server asks for a password.
# WARNING: drops and recreates the named database.
param(
    [string]$Psql = 'psql',
    [string]$HostName = 'localhost',
    [int]$Port = 5432,
    [string]$User = 'postgres',
    [string]$Database = 'akoma_fitness'
)
if (-not (Get-Command $Psql -ErrorAction SilentlyContinue)) {
    throw "psql not found. Add the PostgreSQL bin folder to PATH or pass -Psql <full path to psql>."
}
$base = @('-U', $User, '-h', $HostName, '-p', $Port, '-X', '-q')
& $Psql @base -d postgres -c "DROP DATABASE IF EXISTS $Database" -c "CREATE DATABASE $Database" 2>&1 | Out-Null
& $Psql @base -d $Database -v ON_ERROR_STOP=1 -f sql\01_schema.sql 2>&1 | Out-Null
"schema: exit $LASTEXITCODE"
& $Psql @base -d $Database -v ON_ERROR_STOP=1 -f sql\02_seed.sql 2>&1 | Out-Null
"seed:   exit $LASTEXITCODE"
& $Psql @base -d $Database -v ON_ERROR_STOP=1 -f sql\05_improvement.sql 2>&1 | Out-Null
"improvement (view + index): exit $LASTEXITCODE"
$out = & $Psql @base -d $Database -f sql\03_constraint_tests.sql 2>&1 | Out-String
$lines = $out -split "`n" | Where-Object { $_ -match 'PASS|FAIL' } | ForEach-Object { ($_ -replace '^.*NOTICE:\s*', '').Trim() }
$lines
"tests:  $(@($lines | Where-Object { $_ -like 'PASS*' }).Count) passed, $(@($lines | Where-Object { $_ -like 'FAIL*' }).Count) failed"
