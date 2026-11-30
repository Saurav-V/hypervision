# HyperVision — an IPTV player for Google TV

A light, fast live-TV player for the Google TV Streamer and other Android TV devices. It plays your own `.m3u` playlist, shows a programme guide, and keeps the guide up to date on its own. It plays HLS, DASH and MPEG-TS streams, up to 4K/HDR.

## Install

HyperVision isn't on the Play Store, so it's installed ("sideloaded") from its APK file. The latest version is always at:

```
https://github.com/Saurav-V/hypervision/releases/latest/download/HyperVision.apk
```

**On the TV, with the Downloader app (no computer needed):**
1. Install **Downloader** (by AFTVnews) from the Play Store.
2. Turn on developer mode: **Settings → System → About**, then press **Android TV OS build** about 7 times until it says you're a developer. (Google TV hides the next setting until you do.)
3. Open Downloader, enter the link above, and start the download. When the TV says it can't install apps from this source, choose **Settings**, switch **Downloader** on, then go back. (The same switch is under **Settings → Apps → Security & restrictions → Unknown sources**.)
4. Choose **Install** when asked.

Afterwards you can switch Downloader off again on that screen, or uninstall it; HyperVision stays installed.

To update later, do the same again; your playlist, guide and favourites are kept.

**From a computer with adb:** download the APK from the link above, then:


1. On the TV, go to **Settings → System → About** and press **Android TV OS build** 7 times to turn on developer options.
2. In **Settings → System → Developer options**, turn on **Wireless debugging** and note the IP address and port. If the TV shows a pairing code, pair first with `adb pair <ip>:<pairing-port>`.
3. Connect and install:

```bash
adb connect <tv-ip>:<port>
```

```bash
adb install -r HyperVision.apk
```

## Set up

Open HyperVision and go to **Settings** (the gear at the top of the group list, or the Menu button).

- **Playlist URL**: your provider's `.m3u` / `.m3u8` link.
- **EPG / XMLTV URL(s)**: one guide link per line, plain or `.gz`. Leave it empty if your playlist already names its guide (`url-tvg`).
- **User-Agent**: only if your provider asks for a specific one.
- **EPG refresh**: every 6, 12 or 24 hours, or off. The guide also refreshes when the app opens if it's out of date, and the playlist reloads once a day.

Then choose **Save & load playlist**.

**Easier: set up from your phone.** While Settings is open, the TV shows a web address such as `http://192.168.1.20:8723`. Open it on a phone or computer on the same Wi-Fi to paste your links or upload a `.m3u` file, instead of typing with the remote.

You can also load a playlist file stored on the TV with **Open local file…**, if the TV has a file manager.

## Tips

- **Favourites:** move left onto a channel's name and hold OK. The star fills in, and the channel appears in the **Favourites** group.
- **Programme details:** hold OK on any programme in the guide.
- **Jump to a channel:** type its number on the remote.
- The group list also has **Search** and every group from your playlist.

## Playlist and guide notes

- Channels are matched to the guide by `tvg-id` first, then by name. Names are compared loosely, ignoring things like HD/FHD/4K tags and `UK:`-style prefixes.
- Supported per-channel options: `tvg-id`, `tvg-name`, `tvg-logo`, `tvg-chno`, `group-title`, `#EXTGRP`, `#EXTVLCOPT:http-user-agent` / `http-referrer`, and Kodi-style `url|User-Agent=…&Referer=…`.
- Movies and series entries in the playlist are skipped; HyperVision is for live TV.

## Limitations

- One playlist at a time (you can use several guide sources).
- No catch-up, timeshift or recording.
- The phone setup page has no password. Anyone on your Wi-Fi can reach it, but only while Settings is open on the TV.

## Credits

Fonts: [Jost](https://fonts.google.com/specimen/Jost) (app) and [Righteous](https://fonts.google.com/specimen/Righteous) (banner), both under the SIL Open Font License — see [`licenses/`](licenses/).
