<p align="center">
  <img src="crates/ponos-desktop/assets/icon-512.png" width="96" alt="ponos">
</p>

<h1 align="center">ponos</h1>

<p align="center">
  <a href="README.md">English</a> · <a href="README.ru.md">Русский</a> · <b>Español</b>
</p>

<p align="center">
  Un reproductor para tu propia colección de música: en tu ordenador (Windows, Linux) y en tu teléfono Android.<br>
  <a href="https://github.com/cheesefucker/ponos-music/releases/latest"><b>⬇ Descargar la última versión</b></a>
</p>

<p align="center">
  <img src="docs/screenshots/desktop.jpg" width="56%" alt="ponos en el ordenador">
  <img src="docs/screenshots/phone-now-playing.jpg" width="20%" alt="Reproduciendo en el teléfono">
  <img src="docs/screenshots/phone-album.jpg" width="20%" alt="Página de un álbum en el teléfono">
</p>

> La aplicación está en español, inglés, ruso y kirguís. Usa el idioma del sistema; puedes cambiarlo en **Ajustes → Apariencia → Idioma**.

## Qué hace

- **Reproduce tus archivos de música.** Elige tu carpeta de música y ponos lo organiza todo por artistas y álbumes, encuentra las portadas y une los duplicados.
- **Se ve bien.** Cada portada se convierte en un fondo animado que se mueve con la música.
- **Encuentra música nueva.** Busca en tu biblioteca, en YouTube Music y en Soulseek desde una sola barra de búsqueda. Descarga una canción o un álbum entero con un clic.
- **Descarga torrents.** Pega un enlace magnet o abre un archivo `.torrent`, y la música va directa a tu biblioteca.
- **También funciona en el teléfono.** La app de Android tiene su propia biblioteca para escuchar sin conexión, reproduce la música de tu ordenador en casa y se sincroniza con él.

## Descargar

Abre la [**última versión**](https://github.com/cheesefucker/ponos-music/releases/latest), baja hasta **Assets** y elige el archivo para tu dispositivo:

| Tu dispositivo | Archivo que debes descargar |
| --- | --- |
| Windows 10 / 11 | `ponos-setup-….exe` |
| Ubuntu, Debian, Linux Mint | `ponos_…_amd64.deb` |
| Arch Linux | `ponos-…-x86_64.pkg.tar.zst` |
| Otro Linux (Fedora, …) | `ponos-…-linux-x86_64.tar.gz` |
| Android 8 o más reciente | `ponos-…-android.apk` |

## Instalación

### Windows

1. Ejecuta `ponos-setup-….exe`. No hacen falta permisos de administrador.
2. Si Windows muestra **«Windows protegió su PC»**, pulsa **Más información → Ejecutar de todas formas**. El instalador no está firmado con un certificado de pago y por eso Windows avisa.
3. Deja marcada la opción **Iniciar con Windows** si quieres que ponos arranque con Windows y espere en la bandeja del sistema.

Todo lo que ponos necesita viene incluido en el instalador. No hay que instalar nada más.

### Ubuntu / Debian / Linux Mint

Abre una terminal en la carpeta del archivo descargado y ejecuta:

```bash
sudo apt install ./ponos_*_amd64.deb
```

Después ponos aparecerá en el menú de aplicaciones. Para YouTube instala también un motor de JavaScript: `sudo apt install nodejs`.

### Arch Linux

```bash
sudo pacman -U ./ponos-…-x86_64.pkg.tar.zst
```

ponos aparecerá en el menú de aplicaciones; sus dependencias (ffmpeg, yt-dlp, …) se instalan automáticamente. Para YouTube instala también un motor de JavaScript: `sudo pacman -S deno`.

### Otro Linux

1. Instala `ffmpeg` y `yt-dlp` desde los paquetes de tu distribución. Para YouTube instala también `deno` o `nodejs`.
2. Descomprime el archivo y ejecuta el instalador. Se instala en tu carpeta personal, así que no hace falta `sudo`:

```bash
tar xf ponos-*-linux-x86_64.tar.gz
cd ponos-*-linux-x86_64
./install.sh --autostart   # quita --autostart si no quieres que arranque con el sistema
```

Para desinstalarlo: `./install.sh --uninstall`.

### Android

1. Descarga `ponos-…-android.apk` **en el teléfono** y ábrelo.
2. Si el teléfono lo pide, permite instalar aplicaciones de este origen (tu navegador o gestor de archivos).
3. Actualizaciones: cuando sale una versión nueva, ponos muestra un aviso con el botón **Actualizar**, tanto en el ordenador como en el teléfono (Ajustes → Actualizaciones). Tu música y tus ajustes se conservan.

## Primeros pasos

1. **Elige tu carpeta de música.** En el ordenador abre **Ajustes** y elige la carpeta con tu música y la carpeta de descargas. Por defecto ponos usa las carpetas *Música* y *Descargas* de tu usuario.
2. **Cerrar la ventana no cierra ponos.** Se queda en la bandeja del sistema y la música sigue sonando. Para salir del todo, haz clic derecho en el icono de la bandeja y elige **Salir**.
3. **Conecta tu teléfono** (opcional):
   - ponos tiene que estar abierto en el ordenador y los dos dispositivos deben estar en la misma red Wi-Fi.
   - En el teléfono abre **Ajustes → Servidor** y pulsa **Buscar en la red**. El teléfono encuentra el ordenador y lo recuerda.
   - Si Windows pregunta si permitir a ponos el acceso a la red, permítelo para **redes privadas**.
   - La música añadida en el teléfono se copia sola al ordenador cuando está disponible (por defecto solo por Wi-Fi). Para escuchar un álbum del ordenador sin conexión, ábrelo en el teléfono y pulsa **Descargar al teléfono**; en la misma página está **Quitar del teléfono**.
4. **Soulseek** (opcional): abre **Ajustes → Soulseek**, inventa un nombre de usuario y una contraseña y pulsa **Conectar**. La cuenta se crea automáticamente al entrar por primera vez.

## Atajos útiles (ordenador)

| Tecla | Acción |
| --- | --- |
| Espacio | Reproducir / pausar |
| Ctrl+F o `/` | Buscar |
| Ctrl+← / Ctrl+→ | Canción anterior / siguiente |
| Alt+← / Alt+→ o los botones laterales del ratón | Atrás / adelante |

## ¿Algo no funciona?

- **El teléfono no encuentra el ordenador.** Comprueba que ponos está abierto en el ordenador y que los dos dispositivos están en la misma Wi-Fi. También puedes escribir la dirección a mano en **Ajustes → Servidor**: `http://<IP del ordenador>:8765`.
- **Android no instala el APK.** Permite instalar apps desconocidas para la aplicación con la que abriste el archivo: *Ajustes → Aplicaciones → Acceso especial → Instalar apps desconocidas*.
- **YouTube no suena en Linux.** Actualiza `yt-dlp` y comprueba que `deno` o `node` están instalados.
- **Otra cosa**: [abre un issue](https://github.com/cheesefucker/ponos-music/issues) y cuenta qué ha pasado.

---

<sub>Para desarrolladores: la compilación y la arquitectura están descritas en <a href="docs/DEVELOPMENT.md">docs/DEVELOPMENT.md</a> (en ruso).</sub>
