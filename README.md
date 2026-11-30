# selfhosted-radio

Plays 89.7 KSGN and Classical KUSC and pushes now-playing metadata over a WebSocket.
There's a Node server (this folder) and an Android app (`android/`).

```sh
npm install
npm start          # http://localhost:8080  (PORT / HOST env vars to change)
```

The server advertises itself over mDNS as `_selfhost-radio._tcp` (set `MDNS=0` to turn that off,
`MDNS_NAME=...` to rename it).

## API

| Endpoint | What it does |
|---|---|
| `GET /` | Simple web player |
| `GET /api/info` | `{app, version, api, stations}`; clients use it to confirm a server is genuine |
| `GET /api/stations` | Stations and their stream URLs |
| `GET /stream/:station/:stream` | Proxied live audio (`/stream/kusc/mp3-256`, `/stream/ksgn/aac`, …). Send `Icy-MetaData: 1` to get in-band ICY titles too. |
| `GET /api/now-playing[/:station]` | One-shot metadata fetch |
| `WS /ws[?station=ksgn,kusc]` | Live metadata |

### WebSocket messages

Server → client:
```jsonc
{ "type": "subscribed", "stations": ["kusc"] }
{ "type": "nowPlaying", "station": "kusc", "updatedAt": "...",
  "track":    { "id", "title", "artist", "composer", "album", "performers", "label",
                "isrc", "category", "isMusic", "startedAt", "endsAt", ... },
  "lastSong": { /* most recent music item; for KSGN, track is often a jingle/ID */ } }
{ "type": "error", "station": "ksgn", "message": "..." }
```
`nowPlaying` is sent immediately on subscribe (if cached) and again whenever the track changes.

Client → server: `{"type":"subscribe","stations":["ksgn"]}`, `{"type":"ping"}`.

Stations are polled only while at least one WebSocket client is subscribed.

## Where the data comes from

**KSGN** runs two channels: `ksgn` (89.7 FM) and `ksgn-stream` (streaming-only).
- KSGN runs two channels. **Channel 2** (`live-player2.php`, `now-playing2.json`) is the FM broadcast: it carries
  the on-air shows and the FCC legal ID. **Channel 1** (`live-player.php`, `now-playing1.json`) is a separate
  streaming-only channel; its legal ID is "LID-Stream Radio App". The app and server use channel 2.
- `ksgn-stream` uses only the direct Radiomast `<source>` tags on `live-player.php`: AAC 64k and 64k **mono** MP3.
  That page's `ksgn.com/assets/audio/stream/*` aliases point elsewhere, so they're ignored.
- `ksgn` streams are **discovered at runtime** and merged, best first (`src/discovery.js`):
  - the `<source>` tags on `https://ksgn.com/live-player2.php`: AAC 64k and MP3 64k (Radiomast)
  - TuneIn's public listing for the station, `https://opml.radiotime.com/Tune.ashx?id=s35313&render=json`:
    **AAC 128k (HLS)** and **MP3 128k**. KSGN's own pages only offer 64k. I verified with ffprobe
    that these are real 128k stereo encodes carrying the same programming as channel 2.
  - `ksgn.com/assets/audio/stream/aac/`, which redirects to a **plain (non-HLS) AAC 128k** of the same feed. It beats
    the HLS copy at the same bitrate because it carries ICY metadata and proxies fully.
- Stream ids are `<codec>-<bitrate>` (`aac-128`, `mp3-128`, `aac-64`, `mp3-64`), so `/stream/ksgn/aac-128` keeps
  working when URLs change. Results are cached for an hour. If both sources fail, the server keeps the last list or
  uses the built-in fallback in `src/stations.js`.
- For HLS through the server, only the playlist is proxied. The audio segments come straight from Radiomast.
- Metadata: `https://ksgn.com/api/now-playing/now-playing2.json`, newest item first, times in UTC.
  `category` is `SONG`/`XSONG` for music, and `XIMAGE`/`XJINGLE`/`PROMO`/`SHOW`/`LID`/… for everything else.
  It's polled every 15s.

**Classical California / KUSC**: every channel on the site, discovered at runtime (`src/kusc.js`) and cached for a day:
1. `https://www.classicalcalifornia.org/streams` lists each channel's Triton station id: `KUSC` plus `CC1_S01`…`CC9_S01`.
2. `/playlist?stream=<id>` server-renders that channel (`initialStream`) with its name, description and artwork.
3. Triton provisioning (`playerservices.streamtheworld.com/api/livestream?station=<id>`) lists the mounts. Streams are
   `…/api/livestream-redirect/<mount>_SC`. The `_SC` suffix matters: it serves plain audio with ICY metadata, while the
   bare mount serves FLV.
4. Now playing: `https://schedule.kusc.org/v3/songs/<id>/now`. The flagship sends `id`, `media_type` and
   `AirStoptime`. The other channels don't, so the id is derived from `MMID` and the end time comes from `end.dateTime`.

| Channel (id) | Streams |
|---|---|
| Classical KUSC (`kusc`) | MP3 256/128/96/64/32, AAC 96/64/32 |
| Glissando, Arcade, Ultimate 101, Movie Magic Radio, The Great Escape, Classical Americana, Nuestra Música (English / Español) (`cc*-s01`) | HE-AAC 96, 32 |

A built-in snapshot of this list is used until discovery succeeds, or if it fails.

**Quality.** The Android app has a **Default quality** setting (32 / 64 / 96 / 128 / 256 / Max), which defaults to 128.
Each channel uses exactly that bitrate if it offers it, otherwise the next higher one, otherwise its highest. At the
same bitrate, AAC beats MP3. Picking a stream on a channel's card overrides it for that channel until the default is
changed again.

None of the metadata endpoints send CORS headers, so the server polls them; browsers can't fetch them directly.

## Android app (`android/`)

Jetpack Compose, Material 3 Expressive, Media3. Runs on Android 9+ (minSdk 28).

- **Source: On device** does the extraction itself, with no server. It reads KSGN's `<source>` tags,
  probes `icy-br`, and polls the KSGN and KUSC metadata endpoints, the same as the server does.
- **Source: Server** finds a server automatically, or you can enter one by address. Streams go
  through the server's `/stream` proxy, and metadata comes over `/ws`.
- **Appearance:** Settings has a brightness choice (System / Light / Dark) and a color choice: Wallpaper (Android 12+),
  nine preset seed colors, or any hue from a slider. The full color scheme is generated from the seed with Material
  Color Utilities (via MaterialKolor, using the 2025 / M3 Expressive spec). Android 9–11 default to the brand seed.
- Playback runs in a `MediaSessionService`, so you get background audio, the media notification,
  lock-screen controls, Bluetooth and Android Auto, all showing live track metadata.

Build: open `android/` in Android Studio, or run
`cd android && ./gradlew assembleDebug` (needs JDK 17+ and SDK Platform 37.1).

### Finding the server across subnets / VLANs

mDNS is link-local: it uses multicast with TTL 1, so routers never forward it, and no app can
change that. The app searches three ways at once:

1. **mDNS on the local link.** This works out of the box on the same subnet.
2. **mDNS through a reflector/gateway.** If the router re-broadcasts mDNS between VLANs, the server
   shows up as if it were local. Examples: Avahi `enable-reflector=yes`, UniFi "Multicast DNS",
   OpenWrt `umdns`, Cisco/Aruba mDNS gateway, pfSense/OPNsense "mDNS Repeater".
3. **Wide-area DNS-SD (RFC 6763)** over your normal DNS server, which routes anywhere. The app reads
   the network's DNS servers and search domains, and also checks the subnet's reverse zone
   (`lb._dns-sd._udp.<subnet>.in-addr.arpa`), so **no phone configuration is needed**.

For option 3, add the records to dnsmasq or Pi-hole (`/etc/dnsmasq.d/radio.conf`). This example
assumes the server is at 192.168.1.10:8080 and clients are on 10.0.20.0/24:

```
# Tell clients on 10.0.20.0/24 to browse home.arpa (one line per client subnet)
ptr-record=lb._dns-sd._udp.0.20.0.10.in-addr.arpa,home.arpa
ptr-record=b._dns-sd._udp.0.20.0.10.in-addr.arpa,home.arpa

# The service itself
ptr-record=_selfhost-radio._tcp.home.arpa,Radio._selfhost-radio._tcp.home.arpa
srv-host=Radio._selfhost-radio._tcp.home.arpa,radio.home.arpa,8080
txt-record=Radio._selfhost-radio._tcp.home.arpa,"path=/","api=1"
host-record=radio.home.arpa,192.168.1.10
```

The reverse-zone name is the client subnet's address with the host bits zeroed, written backwards
(`10.0.20.0/24` becomes `0.20.0.10.in-addr.arpa`). If you'd rather not use it, put `home.arpa` in
DHCP's search domain, or type it into the app under **Settings → Other subnets**.
Manual entry (`host[:port]`, where the port defaults to 8080) always works as a fallback.
