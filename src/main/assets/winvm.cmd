@echo off
setlocal EnableExtensions

echo A otimizar o Windows, nao feches esta janela...

rem ==========================================================
rem CONFIGURACAO DA SUBSTITUICAO DE DUAS PASTAS
rem Altera estes valores antes de usar.
rem No ISO, coloca as pastas em: WinVM\PASTA1 e WinVM\PASTA2
rem O destino e a pasta PAI que ja contem as duas pastas.
rem ==========================================================
set "DESTINO=C:\Windows\System32\spp\tokens\skus"
set "PASTA1=csvlk-pack"
set "PASTA2=EnterpriseS"
set "ORIGEM=%~dp0WinVM"

rem ==========================================================
rem OTIMIZACOES DO WINDOWS (conteudo original)
rem ==========================================================
powercfg /h off
powercfg /setactive 8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c
powercfg /change monitor-timeout-ac 0
for %%s in (WSearch SysMain DiagTrack) do (sc stop %%s & sc config %%s start= disabled)
reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Explorer\VisualEffects" /v VisualFXSetting /t REG_DWORD /d 2 /f
reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize" /v EnableTransparency /t REG_DWORD /d 0 /f
reg add "HKCU\System\GameConfigStore" /v GameDVR_Enabled /t REG_DWORD /d 0 /f
reg add "HKLM\SOFTWARE\Policies\Microsoft\Windows\DataCollection" /v AllowTelemetry /t REG_DWORD /d 0 /f

if exist "%~dp0store\Add-Store.cmd" call "%~dp0store\Add-Store.cmd" <nul

rem ==========================================================
rem SUBSTITUICAO DAS DUAS PASTAS
rem Por seguranca, nao permite destinos dentro de %windir%.
rem Faz backup antes de substituir.
rem ==========================================================

rem Exige administrador.
net session >nul 2>&1
if errorlevel 1 (
    echo ERRO: Executa este ficheiro como Administrador.
    exit /b 20
)

rem A pasta de destino tem de existir; nao e criada.
if not exist "%DESTINO%\" (
    echo ERRO: A pasta de destino nao existe: "%DESTINO%"
    exit /b 21
)

if not exist "%DESTINO%\%PASTA1%\" (
    echo ERRO: A primeira pasta de destino nao existe: "%DESTINO%\%PASTA1%"
    exit /b 23
)
if not exist "%DESTINO%\%PASTA2%\" (
    echo ERRO: A segunda pasta de destino nao existe: "%DESTINO%\%PASTA2%"
    exit /b 24
)
if not exist "%ORIGEM%\%PASTA1%\" (
    echo ERRO: A primeira pasta de origem nao existe: "%ORIGEM%\%PASTA1%"
    exit /b 25
)
if not exist "%ORIGEM%\%PASTA2%\" (
    echo ERRO: A segunda pasta de origem nao existe: "%ORIGEM%\%PASTA2%"
    exit /b 26
)

rem Concede permissao de modificacao ao utilizador atual na pasta de destino.
icacls "%DESTINO%" /grant "%USERDOMAIN%\%USERNAME%:(OI)(CI)M" /C
if errorlevel 1 (
    echo ERRO: Nao foi possivel conceder permissao na pasta de destino.
    exit /b 27
)

for /f %%i in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd_HHmmss"') do set "STAMP=%%i"
set "BACKUP=%DESTINO%\_Backup_WinVM_%STAMP%"
mkdir "%BACKUP%" 2>nul
if not exist "%BACKUP%\" (
    echo ERRO: Nao foi possivel criar a copia de seguranca.
    exit /b 28
)

echo.
echo Destino: "%DESTINO%"
echo Backup: "%BACKUP%"
choice /c SN /n /m "Fazer backup e substituir as duas pastas? [S/N] "
if errorlevel 2 exit /b 0

robocopy "%DESTINO%\%PASTA1%" "%BACKUP%\%PASTA1%" /E /COPY:DAT /DCOPY:DAT /R:2 /W:2 /XJ
if errorlevel 8 (
    echo ERRO: Falha no backup de %PASTA1%. Nada foi substituido.
    exit /b 29
)

robocopy "%DESTINO%\%PASTA2%" "%BACKUP%\%PASTA2%" /E /COPY:DAT /DCOPY:DAT /R:2 /W:2 /XJ
if errorlevel 8 (
    echo ERRO: Falha no backup de %PASTA2%. Nada foi substituido.
    exit /b 30
)

rem /MIR substitui o conteudo, incluindo a remocao de ficheiros que nao existam na origem.
robocopy "%ORIGEM%\%PASTA1%" "%DESTINO%\%PASTA1%" /MIR /COPY:DAT /DCOPY:DAT /R:2 /W:2 /XJ
if errorlevel 8 (
    echo ERRO: Falha ao substituir %PASTA1%. Consulta o backup.
    exit /b 31
)

robocopy "%ORIGEM%\%PASTA2%" "%DESTINO%\%PASTA2%" /MIR /COPY:DAT /DCOPY:DAT /R:2 /W:2 /XJ
if errorlevel 8 (
    echo ERRO: Falha ao substituir %PASTA2%. Consulta o backup.
    exit /b 32
)

echo.
echo Otimizacoes e substituicao concluidas.
echo Backup das pastas originais: "%BACKUP%"
exit /b 0
