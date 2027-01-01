# WinVM (v0.1)

## Compilar
- Android Studio: abrir a pasta e fazer Build APK; ou
- GitHub: enviar para um repositório (incluindo `.github`) e descarregar o APK em Actions.

## Preparar o telemóvel (uma vez)
1. Instalar o Termux (F-Droid ou GitHub) e um visualizador VNC (ex.: AVNC).
2. No Termux:
   mkdir -p ~/.termux && echo "allow-external-apps=true" >> ~/.termux/termux.properties
   termux-setup-storage
3. Para SD/OTG: dar ao Termux "Acesso a todos os ficheiros" nas definições do Android.
4. Na app: "Instalar QEMU no Termux".

## SD / OTG
Usar caminhos do tipo /storage/XXXX-XXXX/VM/win10.qcow2 (ver com `ls /storage` ou num gestor de ficheiros).
Formatar em exFAT. O acesso a OTG depende do telemóvel.

## Desligar
Desligar dentro do Windows, ou escrever `system_powerdown` na sessão do Termux.
"Forçar paragem" pode corromper o disco.

## v0.2
Várias máquinas, VNC integrado (porta 5900+n, sem palavra-passe), controlo por QMP (porta 4440+n), ambos só em 127.0.0.1.
Não incluído: pasta partilhada, áudio, lista/eliminação de ficheiros de disco, gráficos de CPU, biblioteca Material 3.

## USB OTG (experimental)
Sistema > Instalar QEMU com USB; ativar "USB OTG" na máquina; arrancar; USB OTG Manager.
Control, bulk e interrupt via usbredir (portas 4540+ em 127.0.0.1). Sem isócronas (webcams, áudio) e sem câmara do telemóvel.
