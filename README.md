# HyperVision — an IPTV player for Google TV

A lightweight live-TV IPTV player for the Google TV Streamer (4K) and other Android TV devices.
It plays your own `.m3u` playlists, shows an XMLTV programme guide, and refreshes the guide on a schedule.

- **Small and quick.** The release APK is about 1.3 MB. It uses plain Android Views and no Compose or Leanback. The whole guide grid is one custom view drawn on a canvas, so each D-pad press costs one redraw.
- **Plays most stream types** through Media3/ExoPlayer: HLS, DASH and MPEG-TS, up to 4K/HDR. If a URL has no file extension and the first attempt fails, the player retries it as HLS. It also recovers when a live stream falls behind and reconnects on its own after errors.
- **EPG:** reads XMLTV files, plain or gzipped, and several sources at once. The parser streams the file instead of loading it all, then stores the guide in SQLite. It keeps only the channels in your playlist and only from 6 hours ago to 8 days ahead, so large provider guides stay small.
- **Automatic EPG refresh** every 6, 12 or 24 hours (or off) using WorkManager. The guide also refreshes when the app starts if it is out of date, and the playlist refreshes once a day.
- **Setup from your phone:** while Settings is open, the TV runs a small web page at `http://<tv-ip>:8723`. You can paste URLs or upload a `.m3u` file there instead of typing with the remote.

## Installing on the Google TV Streamer

1. On the Streamer, go to **Settings → System → About** and press **Android TV OS build** 7 times to turn on developer options.
2. Go to **Settings → System → Developer options** and turn on **USB debugging** and **Wireless debugging**. Note the IP address and port shown there.
3. On your computer, run the two commands below. On Android 11+, you may first need to pair with `adb pair <ip>:<pair-port>` using the code shown on the TV.

```bash
adb connect <streamer-ip>:5555
```

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

### Playlist support

`#EXTM3U` header: `url-tvg`, `x-tvg-url` and `tvg-url`. These are used when no EPG URL is set in Settings.

`#EXTINF` attributes: `tvg-id`, `tvg-name`, `tvg-logo`, `tvg-chno`, `group-title`.

Other per-channel options:
- `#EXTGRP`
- `#EXTVLCOPT:http-user-agent` and `#EXTVLCOPT:http-referrer`
- Kodi-style `url|User-Agent=…&Referer=…`

VOD entries (`/movie/` and `/series/` URLs) are skipped, because this is a live-TV player.

Sources can be `http(s)://` URLs, files uploaded through the phone setup page, or `content://` files from a file picker if the device has one.

### How channels are matched to the EPG

1. The channel's `tvg-id` is compared with the XMLTV channel id. Case is ignored.
2. If that fails, the names are compared loosely. Case, punctuation, `[..]`/`(..)` suffixes, `UK:`-style prefixes and quality tags such as HD, FHD and 4K are ignored.

## Project layout

```
app/src/main/java/dev/iptvplayer/
  data/   M3uParser, XmltvParser, EpgMapper, EpgImporter, Db (SQLite), Repo, Prefs, Net
  ui/     MainActivity (guide + player), EpgView (canvas grid), EpgCache, LogoLoader,
          PlayerController (ExoPlayer), GroupAdapter, SettingsActivity
  work/   RefreshWorker (periodic EPG refresh)
  remote/ SetupServer (LAN setup page)
```

Run the parser unit tests with:

```bash
./gradlew testDebugUnitTest
```

## Limitations

- There is one playlist at a time. You can set several EPG sources.
- No catch-up, timeshift or recording.
- No authentication on the phone setup page. Anyone on your local network can reach it, but only while the Settings screen is open on the TV.
