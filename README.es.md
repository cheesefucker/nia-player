<p align="center">
  <img src="crates/nia-desktop/assets/icon-512.png" width="96" alt="nia">
</p>

<h1 align="center">nia</h1>

<p align="center">
  <a href="README.md">English</a> · <a href="README.ru.md">Русский</a> · <b>Español</b>
</p>

<p align="center">
  Un reproductor para tu propia colección de música: en tu ordenador (Windows, Linux) y en tu teléfono Android.<br>
  <a href="https://github.com/cheesefucker/nia-player/releases/latest"><b>⬇ Descargar la última versión</b></a>
</p>

<p align="center">
  <img src="docs/screenshots/desktop-demo-1.gif" width="65%" alt="nia en el ordenador">
</p>

<p align="center">
  <img src="docs/screenshots/desktop-demo-2.gif" width="65%" alt="nia en el ordenador">
</p>

<p align="center">
  <img src="docs/screenshots/desktop-demo-3.gif" width="65%" alt="nia en el ordenador">
</p>

<p align="center">
  <img src="docs/screenshots/phone-demo-1.gif" width="34%" alt="nia en el teléfono">
  <img src="docs/screenshots/phone-demo-2.gif" width="34%" alt="nia en el teléfono">
</p>

> La aplicación está en español, inglés, ruso y kirguís. Usa el idioma del sistema; puedes cambiarlo en **Ajustes → Apariencia → Idioma**.

## Qué hace

- **Reproduce tus archivos de música.** Elige tu carpeta de música y nia lo organiza todo por artistas y álbumes, encuentra las portadas y une los duplicados.
- **Se ve bien.** Cada portada se convierte en un fondo animado que se mueve con la música.
- **Encuentra música nueva.** Busca en tu biblioteca, en YouTube Music y en Soulseek desde una sola barra de búsqueda. Descarga una canción o un álbum entero con un clic.
- **Descarga torrents.** Pega un enlace magnet o abre un archivo `.torrent`, y la música va directa a tu biblioteca.
- **También funciona en el teléfono.** La app de Android tiene su propia biblioteca para escuchar sin conexión, su propia búsqueda en YouTube y Soulseek, y recibe música de otras apps: **Compartir → nia** con archivos de audio, un zip con un álbum, un enlace magnet o un `.torrent`.
- **Conecta tus dispositivos.** Empareja tu teléfono y tus ordenadores en la Wi-Fi de casa: escucha la música de uno en otro, envía un álbum a otro dispositivo con un toque o mantén las bibliotecas sincronizadas. Tú decides qué puede hacer cada par: escuchar, descargar, añadir, borrar.

## Descargar

Abre la [**última versión**](https://github.com/cheesefucker/nia-player/releases/latest), baja hasta **Assets** y elige el archivo para tu dispositivo:

| Tu dispositivo | Archivo que debes descargar |
| --- | --- |
| Windows 10 / 11 | `nia-setup-….exe` |
| Ubuntu, Debian, Linux Mint | `nia_…_amd64.deb` |
| Arch Linux | `nia-…-x86_64.pkg.tar.zst` |
| Otro Linux (Fedora, …) | `nia-…-linux-x86_64.tar.gz` |
| Android 8 o más reciente | `nia-…-android.apk` |

## Instalación

### Windows

1. Ejecuta `nia-setup-….exe`. No hacen falta permisos de administrador.
2. Si Windows muestra **«Windows protegió su PC»**, pulsa **Más información → Ejecutar de todas formas**. El instalador no está firmado con un certificado de pago y por eso Windows avisa.
3. Deja marcada la opción **Iniciar con Windows** si quieres que nia arranque con Windows y espere en la bandeja del sistema.

Todo lo que nia necesita viene incluido en el instalador. No hay que instalar nada más.

### Ubuntu / Debian / Linux Mint

Abre una terminal en la carpeta del archivo descargado y ejecuta:

```bash
sudo apt install ./nia_*_amd64.deb
```

Después nia aparecerá en el menú de aplicaciones. Para YouTube instala también un motor de JavaScript: `sudo apt install nodejs`.

### Arch Linux

Este comando descarga la última versión y la instala. Ejecútalo de nuevo para actualizar:

```bash
curl -fLo /tmp/nia.pkg.tar.zst "$(curl -fsSL https://api.github.com/repos/cheesefucker/nia-player/releases/latest | grep -o '"browser_download_url": *"[^"]*\.pkg\.tar\.zst' | cut -d'"' -f4)" && sudo pacman -U /tmp/nia.pkg.tar.zst
```

O instala un archivo ya descargado:

```bash
sudo pacman -U ./nia-…-x86_64.pkg.tar.zst
```

nia aparecerá en el menú de aplicaciones; sus dependencias (ffmpeg, yt-dlp, …) se instalan automáticamente. Para YouTube instala también un motor de JavaScript: `sudo pacman -S deno`.

### Otro Linux

1. Instala `ffmpeg` y `yt-dlp` desde los paquetes de tu distribución. Para YouTube instala también `deno` o `nodejs`.
2. Descomprime el archivo y ejecuta el instalador. Se instala en tu carpeta personal, así que no hace falta `sudo`:

```bash
tar xf nia-*-linux-x86_64.tar.gz
cd nia-*-linux-x86_64
./install.sh --autostart   # quita --autostart si no quieres que arranque con el sistema
```

Para desinstalarlo: `./install.sh --uninstall`.

### Android

1. Descarga `nia-…-android.apk` **en el teléfono** y ábrelo.
2. Si el teléfono lo pide, permite instalar aplicaciones de este origen (tu navegador o gestor de archivos).
3. Actualizaciones: cuando sale una versión nueva, nia muestra un aviso con el botón **Actualizar**, tanto en el ordenador como en el teléfono (Ajustes → Actualizaciones). Tu música y tus ajustes se conservan.

## Primeros pasos

1. **Elige tu carpeta de música.** En el ordenador abre **Ajustes** y elige la carpeta con tu música y la carpeta de descargas. Por defecto nia usa las carpetas *Música* y *Descargas* de tu usuario.
2. **Cerrar la ventana no cierra nia.** Se queda en la bandeja del sistema y la música sigue sonando. Para salir del todo, haz clic derecho en el icono de la bandeja y elige **Salir**.
3. **Conecta tus dispositivos** (opcional):
   - Abre nia en los dos dispositivos. Deben estar en la misma red Wi-Fi.
   - Abre **Dispositivos** (en el ordenador está en la barra lateral; en el teléfono, en **Más → Dispositivos**). El otro dispositivo aparece en **Cerca**: pulsa **Emparejar**.
   - Elige el **acceso compartido**: *Escuchar*, *Descargar*, *Añadir*, *Borrar*. Es igual para ambos dispositivos, y el otro lado puede desmarcar lo que no quiera.
   - Comprueba que el código coincide en las dos pantallas y confirma en el otro dispositivo.
   - Si Windows pregunta si permitir a nia el acceso a la red, permítelo para **redes privadas**.
   - Ahora los álbumes del dispositivo emparejado aparecen en tu biblioteca y suenan por la red. Activa **Sincronización** en la tarjeta del dispositivo para descargar todo lo que aún no tienes; las canciones nuevas se descargarán solas mientras esté activada. Para copiar un solo álbum, ábrelo y pulsa **Enviar al dispositivo**.
   - Los dispositivos no emparejados no ven tu biblioteca. Puedes cambiar el acceso o **Desemparejar** en cualquier momento; el cambio se aplica en ambos lados.
4. **Soulseek** (opcional): abre **Ajustes → Soulseek**, inventa un nombre de usuario y una contraseña y pulsa **Conectar**. La cuenta se crea automáticamente al entrar por primera vez.

## Atajos útiles (ordenador)

| Tecla | Acción |
| --- | --- |
| Espacio | Reproducir / pausar |
| Ctrl+F o `/` | Buscar |
| Ctrl+← / Ctrl+→ | Canción anterior / siguiente |
| Alt+← / Alt+→ o los botones laterales del ratón | Atrás / adelante |

## ¿Algo no funciona?

- **El otro dispositivo no aparece en Cerca.** Comprueba que nia está abierto en los dos dispositivos, que están en la misma Wi-Fi (no en una red de invitados) y que **Participar en la red de dispositivos** está activado en **Dispositivos**. En Windows, permite nia en el firewall para redes privadas.
- **Android no instala el APK.** Permite instalar apps desconocidas para la aplicación con la que abriste el archivo: *Ajustes → Aplicaciones → Acceso especial → Instalar apps desconocidas*.
- **YouTube no suena en Linux.** Actualiza `yt-dlp` y comprueba que `deno` o `node` están instalados.
- **Otra cosa**: [abre un issue](https://github.com/cheesefucker/nia-player/issues) y cuenta qué ha pasado.

## 💖 Apoyar el proyecto

nia es gratis y seguirá siéndolo. Si te gusta, apoya el desarrollo con cripto:

| | |
|---|---|
| <img src="docs/donate/btc.png" width="90" alt="Código QR de la dirección Bitcoin"> | **₿ Bitcoin**<br>[`bc1qaz03zypnf7c9m5at5muvatxg3mjdm0c5832edh`](https://blockstream.info/address/bc1qaz03zypnf7c9m5at5muvatxg3mjdm0c5832edh) |
| <img src="docs/donate/eth.png" width="90" alt="Código QR de la dirección Ethereum"> | **Ξ Ethereum**<br>[`0x175d110451a5cf436d24055fC933625fCf73D65E`](https://etherscan.io/address/0x175d110451a5cf436d24055fC933625fCf73D65E) |

## Licencia

nia es software libre: puedes redistribuirlo y/o modificarlo bajo los términos de la GNU General Public License publicada por la Free Software Foundation, versión 3.

El texto completo está en el archivo [LICENSE](LICENSE).

---

<sub>Para desarrolladores: la compilación y la arquitectura están descritas en <a href="docs/DEVELOPMENT.md">docs/DEVELOPMENT.md</a> (en ruso).</sub>
