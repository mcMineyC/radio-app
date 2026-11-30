// Channel registry. Each channel ("station" in the API) has audio streams and
// a metadata source the server polls. Grouped by `network`.
//
// KSGN (89.7, Riverside) runs two channels:
//   - ksgn: the over-the-air FM feed (metadata channel 2: on-air shows, FCC
//     legal IDs; holiday format in season). Streams: live-player2.php (64k),
//     TuneIn s35313 (128k MP3 + AAC/HLS), and ksgn.com/assets/audio/stream/aac/
//     (128k AAC; it's linked from live-player.php but carries this channel).
//   - ksgn-stream: a streaming-only channel (metadata channel 1; legal ID
//     "Stream Radio App"). Streams: live-player.php's direct Radiomast sources
//     (64k AAC; 64k mono MP3). Its ksgn.com/assets aliases are ignored.
//   Now-playing: https://ksgn.com/api/now-playing/now-playing{1,2}.json.
//
// Classical California / KUSC: every channel on classicalcalifornia.org/streams
//   (see kusc.js), each a Triton station with its own now-playing feed.

import { discoverStreams } from './discovery.js';
import { discoverKuscChannels, KUSC_FALLBACK } from './kusc.js';

const KSGN_NETWORK = 'KSGN';
const RADIOMAST = 'https://streams.radiomast.io';

const KSGN_CHANNELS = [
  {
    id: 'ksgn',
    name: '89.7 KSGN',
    network: KSGN_NETWORK,
    description: 'The 89.7 FM broadcast.',
    homepage: 'https://ksgn.com',
    discover: {
      pageUrl: 'https://ksgn.com/live-player2.php',
      tuneInId: 's35313',
      aliases: [{ url: 'https://ksgn.com/assets/audio/stream/aac/', stableHost: 'streams.radiomast.io', codec: 'aac' }],
    },
    // Fallback if discovery fails (Nov 2026).
    streams: [
      { id: 'aac-128', codec: 'aac', bitrate: 128, contentType: 'audio/aac', url: `${RADIOMAST}/a77faa55-787a-4816-930b-140cc7182e2a` },
      { id: 'mp3-128', codec: 'mp3', bitrate: 128, contentType: 'audio/mpeg', url: `${RADIOMAST}/8b46fb81-8fbb-4d3f-8d02-9ad8025d0062` },
      { id: 'aac-64', codec: 'aac', bitrate: 64, contentType: 'audio/aacp', url: `${RADIOMAST}/9d92cf7f-ff43-4df9-bd8f-63d809bd5704` },
      { id: 'mp3-64', codec: 'mp3', bitrate: 64, contentType: 'audio/mpeg', url: `${RADIOMAST}/164e3642-621e-4789-9943-961376ea3b63` },
    ],
    metadata: { kind: 'ksgn', url: 'https://ksgn.com/api/now-playing/now-playing2.json' },
  },
  {
    id: 'ksgn-stream',
    name: 'KSGN Stream',
    network: KSGN_NETWORK,
    description: 'Streaming-only channel of Christian contemporary music.',
    homepage: 'https://ksgn.com/live-player.php',
    discover: { pageUrl: 'https://ksgn.com/live-player.php', onlyHosts: ['streams.radiomast.io'] },
    streams: [
      { id: 'aac-64', codec: 'aac', bitrate: 64, contentType: 'audio/aacp', url: `${RADIOMAST}/9a42ad42-0c87-471a-bf03-93d0f5ed8d46` },
      { id: 'mp3-64', codec: 'mp3', bitrate: 64, contentType: 'audio/mpeg', url: `${RADIOMAST}/d33ad286-2842-463d-9f2b-6310e9beb4db` },
    ],
    metadata: { kind: 'ksgn', url: 'https://ksgn.com/api/now-playing/now-playing1.json' },
  },
];

// --- KUSC channel list cache --------------------------------------------------
const CHANNELS_TTL_MS = 24 * 60 * 60 * 1000;
const CHANNELS_RETRY_MS = 10 * 60 * 1000;
const kusc = { channels: KUSC_FALLBACK, discovered: false, expires: 0, pending: null };

async function kuscChannels() {
  if (kusc.expires > Date.now()) return kusc.channels;
  // Serve what we have; the first call (startup) waits for discovery.
  kusc.pending ??= discoverKuscChannels()
    .then((channels) => {
      if (!channels.length) throw new Error('no channels');
      const before = kusc.channels.map((c) => c.id).join();
      kusc.channels = channels;
      kusc.discovered = true;
      kusc.expires = Date.now() + CHANNELS_TTL_MS;
      if (before !== channels.map((c) => c.id).join()) {
        console.log(`KUSC channels: ${channels.map((c) => `${c.name} (${c.id})`).join(', ')}`);
      }
    })
    .catch((err) => {
      console.warn(`KUSC channel discovery failed (${err.message}); using ${kusc.discovered ? 'cached' : 'built-in'} list`);
      kusc.expires = Date.now() + CHANNELS_RETRY_MS;
    })
    .finally(() => { kusc.pending = null; });
  if (!kusc.discovered) await kusc.pending;
  return kusc.channels;
}

export async function getStations() {
  return [...KSGN_CHANNELS, ...(await kuscChannels())];
}

export async function getStation(id) {
  return (await getStations()).find((s) => s.id === id) ?? null;
}

// --- Per-channel stream discovery cache (KSGN) -------------------------------
const DISCOVERY_TTL_MS = 60 * 60 * 1000;
const RETRY_AFTER_FAILURE_MS = 5 * 60 * 1000;
const cache = new Map(); // station id -> { streams, expires, pending }

// Returns the station's current streams: discovered ones when available,
// otherwise the hardcoded fallback.
export async function getStreams(station) {
  if (!station.discover) return station.streams;
  const entry = cache.get(station.id);
  if (entry?.streams && entry.expires > Date.now()) return entry.streams;
  if (entry?.pending) return entry.pending;

  const pending = discoverStreams(station.discover, [...(entry?.streams ?? []), ...station.streams])
    .then((streams) => {
      const prev = cache.get(station.id)?.streams;
      if (prev && prev.map((s) => s.url).join() !== streams.map((s) => s.url).join()) {
        console.log(`[${station.id}] stream URLs changed:`, streams.map((s) => s.url));
      }
      cache.set(station.id, { streams, expires: Date.now() + DISCOVERY_TTL_MS });
      return streams;
    })
    .catch((err) => {
      const streams = entry?.streams ?? station.streams;
      console.warn(`[${station.id}] stream discovery failed (${err.message}); using ${entry?.streams ? 'cached' : 'fallback'} streams`);
      cache.set(station.id, { streams, expires: Date.now() + RETRY_AFTER_FAILURE_MS });
      return streams;
    });
  cache.set(station.id, { ...entry, pending });
  return pending;
}

// Public view of a station (what clients see from /api/stations).
export async function publicStation(s) {
  const streams = await getStreams(s);
  return {
    id: s.id,
    name: s.name,
    network: s.network,
    description: s.description ?? null,
    image: s.image ?? null,
    homepage: s.homepage,
    streams: streams.map(({ id, codec, bitrate, contentType }) => ({
      id, codec, bitrate, contentType,
      url: `/stream/${s.id}/${id}`,
    })),
    websocket: `/ws?station=${s.id}`,
  };
}
