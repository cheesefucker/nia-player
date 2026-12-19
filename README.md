<p align="center">
  <img src="crates/nia-desktop/assets/icon-512.png" width="96" alt="nia">
</p>

<h1 align="center">nia</h1>

<p align="center">
  <b>English</b> · <a href="README.ru.md">Русский</a> · <a href="README.es.md">Español</a>
</p>

<p align="center">
  A player for your own music collection: on your computer (Windows, Linux) and on your Android phone.<br>
  <a href="https://github.com/cheesefucker/nia-player/releases/latest"><b>⬇ Download the latest version</b></a>
</p>

<p align="center">
  <img src="docs/screenshots/desktop-demo-1.gif" width="65%" alt="nia on a computer">
</p>

<p align="center">
  <img src="docs/screenshots/desktop-demo-2.gif" width="65%" alt="nia on a computer">
</p>

<p align="center">
  <img src="docs/screenshots/desktop-demo-3.gif" width="65%" alt="nia on a computer">
</p>

<p align="center">
  <img src="docs/screenshots/phone-demo-1.gif" width="34%" alt="nia on a phone">
  <img src="docs/screenshots/phone-demo-2.gif" width="34%" alt="nia on a phone">
</p>

> The app speaks English, Russian, Spanish and Kyrgyz. It follows your system language; you can change it in **Settings → Appearance → Language**.

## What it does

- **Plays your music files.** Point it at your music folder, and nia sorts everything into artists and albums, finds covers and merges duplicates.
- **Looks good.** Every album cover becomes a moving background that reacts to the music.
- **Finds new music.** Search your library, YouTube Music and Soulseek from one search box. Download a track or a whole album with one click.
- **Downloads torrents.** Paste a magnet link or open a `.torrent` file. The music goes straight into your library.
- **Works on your phone too.** The Android app has its own library for offline listening, its own YouTube and Soulseek search, and takes music from other apps: **Share → nia** with audio files, a zip archive of an album, a magnet link or a `.torrent`.
- **Connects your devices.** Pair your phone and computers on the home Wi-Fi: play music from each other's libraries, send an album to another device in one tap, or keep libraries in sync. You decide what each pair may do — listen, download, add, delete.

## Download

Open the [**latest release**](https://github.com/cheesefucker/nia-player/releases/latest), scroll down to **Assets** and pick the file for your device:

| Your device | File to download |
| --- | --- |
| Windows 10 / 11 | `nia-setup-….exe` |
| Ubuntu, Debian, Linux Mint | `nia_…_amd64.deb` |
| Arch Linux | `nia-…-x86_64.pkg.tar.zst` |
| Other Linux (Fedora, …) | `nia-…-linux-x86_64.tar.gz` |
| Android 8 or newer | `nia-…-android.apk` |

## Install

### Windows

1. Run `nia-setup-….exe`. No administrator rights are needed.
2. If Windows shows **"Windows protected your PC"**, click **More info → Run anyway**. The installer is not signed with a paid certificate, which is why Windows warns about it.
3. Leave **Start with Windows** checked if you want nia to start with Windows and wait in the system tray.

Everything nia needs comes with the installer. You don't have to install anything else.

### Ubuntu / Debian / Linux Mint

Open a terminal in the folder with the downloaded file and run:

```bash
sudo apt install ./nia_*_amd64.deb
```

nia then shows up in your app menu. For YouTube, also install a JavaScript runtime: `sudo apt install nodejs`.

### Arch Linux

This downloads the latest release and installs it. Run it again to update:

```bash
curl -fLo /tmp/nia.pkg.tar.zst "$(curl -fsSL https://api.github.com/repos/cheesefucker/nia-player/releases/latest | grep -o '"browser_download_url": *"[^"]*\.pkg\.tar\.zst' | cut -d'"' -f4)" && sudo pacman -U /tmp/nia.pkg.tar.zst
```

Or install a file you have downloaded:

```bash
sudo pacman -U ./nia-…-x86_64.pkg.tar.zst
```

nia shows up in your app menu; its dependencies (ffmpeg, yt-dlp, …) are installed automatically. For YouTube, also install a JavaScript runtime: `sudo pacman -S deno`.

### Other Linux

1. Install `ffmpeg` and `yt-dlp` from your distribution's packages. For YouTube, also install `deno` or `nodejs`.
2. Unpack the archive and run the installer. It installs into your home folder, so no `sudo` is needed:

```bash
tar xf nia-*-linux-x86_64.tar.gz
cd nia-*-linux-x86_64
./install.sh --autostart   # drop --autostart if you don't want it to start with the system
```

To remove it, run `./install.sh --uninstall`.

### Android

1. Download `nia-…-android.apk` **on your phone** and open it.
2. If the phone asks, allow installing apps from this source (your browser or file manager).
3. Updates: when a new version is out, nia shows a notice with an **Update** button — on the computer and on the phone (Settings → Updates). Your music and settings are kept.

## First steps

1. **Choose your music folder.** On the computer, open **Settings** and pick the folder with your music and the downloads folder. By default nia uses the *Music* and *Downloads* folders of your user.
2. **Closing the window doesn't quit nia.** It goes to the system tray and the music keeps playing. To quit, right-click the tray icon and choose **Quit**.
3. **Connect your devices** (optional):
   - Open nia on both devices. They must be on the same Wi-Fi network.
   - Open **Devices** (on the computer it's in the sidebar, on the phone under **More → Devices**). The other device shows up under **Nearby** — tap **Pair**.
   - Pick the **shared access**: *Listen*, *Download*, *Add*, *Delete*. It is the same for both devices, and the other side can untick what it doesn't want.
   - Check that the code on both screens matches and confirm on the other device.
   - If Windows asks whether to allow nia on the network, allow it for **private networks**.
   - Now the paired device's albums appear in your library and play over the network. Turn on **Sync** on the device card to download everything you don't have yet — new tracks will keep arriving while sync is on. To copy one album, open it and tap **Send to device**.
   - Unpaired devices can't see your library. You can change the access or **Unpair** at any time; it takes effect on both sides.
4. **Soulseek** (optional): open **Settings → Soulseek**, make up any nickname and password, and tap **Connect**. The account is created automatically on first login.

## Handy shortcuts (computer)

| Key | Action |
| --- | --- |
| Space | Play / pause |
| Ctrl+F or `/` | Search |
| Ctrl+← / Ctrl+→ | Previous / next track |
| Alt+← / Alt+→ or the side mouse buttons | Back / forward |

## Problems?

- **The other device doesn't show up under Nearby.** Check that nia is open on both devices, they are on the same Wi-Fi (not a guest network) and **Join the device network** is on in **Devices**. On Windows, allow nia in the firewall for private networks.
- **Android won't install the APK.** Allow installing unknown apps for the app you opened the file with: *Settings → Apps → Special access → Install unknown apps*.
- **YouTube doesn't play on Linux.** Update `yt-dlp` and make sure `deno` or `node` is installed.
- **Something else** — [open an issue](https://github.com/cheesefucker/nia-player/issues) and describe what happened.

## 💖 Support the project

nia is free and stays free. If you like it, you can support development with crypto:

| | |
|---|---|
| <img src="docs/donate/btc.png" width="90" alt="Bitcoin address QR code"> | **₿ Bitcoin**<br>[`bc1qaz03zypnf7c9m5at5muvatxg3mjdm0c5832edh`](https://blockstream.info/address/bc1qaz03zypnf7c9m5at5muvatxg3mjdm0c5832edh) |
| <img src="docs/donate/eth.png" width="90" alt="Ethereum address QR code"> | **Ξ Ethereum**<br>[`0x175d110451a5cf436d24055fC933625fCf73D65E`](https://etherscan.io/address/0x175d110451a5cf436d24055fC933625fCf73D65E) |

## License

nia is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, version 3 of the License.

See the [LICENSE](LICENSE) file for the full text.

---

<sub>For developers: build instructions and architecture notes are in <a href="docs/DEVELOPMENT.md">docs/DEVELOPMENT.md</a> (in Russian).</sub>
