// Classical California (KUSC) channels, discovered from the site:
//   1. https://www.classicalcalifornia.org/streams lists every channel's Triton
//      station id ("playerName": KUSC, CC1_S01 ... CC9_S01).
//   2. /playlist?stream=<id> server-renders that channel as `initialStream`
//      with its display name, description and thumbnail.
//   3. Triton provisioning lists each station's mounts (codec + bitrate).
//      "<mount>_SC" via livestream-redirect serves plain audio + ICY metadata
//      (the bare mount is FLV).
//   4. Now playing: https://schedule.kusc.org/v3/songs/<id>/now (what the site uses).
import { finalizeStreams } from './discovery.js';

const UA = 'Mozilla/5.0 (selfhosted-radio)';
const SITE = 'https://www.classicalcalifornia.org';
const TRITON = 'https://playerservices.streamtheworld.com';
export const NETWORK = 'Classical California';

async function getText(url) {
  const res = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(15_000) });
  if (!res.ok) throw new Error(`${url} -> HTTP ${res.status}`);
  return res.text();
}

// Next.js embeds page data as escaped JSON inside <script> strings.
const unescape = (html) => html.replace(/\\"/g, '"');
const cleanText = (s) => s?.replace(/\\\\n|\\n/g, ' ').replace(/\s+/g, ' ').trim() || null;

export function parsePlayerNames(html) {
  const ids = [...unescape(html).matchAll(/"playerName":"([A-Za-z0-9_]+)"/g)].map((m) => m[1]);
  const unique = [...new Set(ids)];
  // Flagship first, then the rest in site order.
  return unique.includes('KUSC') ? ['KUSC', ...unique.filter((id) => id !== 'KUSC')] : unique;
}

export function parseInitialStream(html) {
  const s = unescape(html);
  const i = s.indexOf('"initialStream":{');
  if (i < 0) return null;
  const chunk = s.slice(i, i + 4000);
  const field = (k) => chunk.match(new RegExp(`"${k}":"((?:[^"\\\\]|\\\\.)*)"`))?.[1] ?? null;
  return {
    name: cleanText(field('name')),
    description: cleanText(field('description')),
    image: chunk.match(/"thumbnail":\{[^}]*?"url":"([^"]+)"/)?.[1] ?? null,
  };
}

export function parseTritonMounts(xml) {
  const out = [];
  for (const [, m] of xml.matchAll(/<mountpoint\s*>([\s\S]*?)<\/mountpoint>/g)) {
    if (!m.includes('<status-code>200<')) continue;
    const mount = m.match(/<mount>([^<]+)<\/mount>/)?.[1];
    const audio = m.match(/<audio\b[^>]*\bcodec="([^"]+)"[^>]*\bbitrate="(\d+)"/);
    if (!mount || !audio) continue;
    const codec = audio[1].startsWith('mp3') ? 'mp3' : 'aac'; // heaacv1/heaacv2 -> aac
    out.push({
      codec,
      bitrate: Math.round(Number(audio[2]) / 1000),
      contentType: codec === 'mp3' ? 'audio/mpeg' : 'audio/aacp',
      url: `${TRITON}/api/livestream-redirect/${mount}_SC`,
    });
  }
  return out;
}

function channel(playerName, info, streams) {
  return {
    id: playerName.toLowerCase().replace(/_/g, '-'), // KUSC -> kusc, CC9_S01 -> cc9-s01
    playerName,
    name: playerName === 'KUSC' ? 'Classical KUSC' : (info?.name ?? playerName),
    network: NETWORK,
    description: info?.description ?? null,
    image: info?.image ?? null,
    homepage: `${SITE}/playlist?stream=${playerName}`,
    streams: finalizeStreams(streams),
    metadata: { kind: 'kusc', url: `https://schedule.kusc.org/v3/songs/${playerName}/now?includeImage=true` },
  };
}

export async function discoverKuscChannels() {
  const ids = parsePlayerNames(await getText(`${SITE}/streams`));
  if (!ids.length) throw new Error('no channels found on /streams');
  const channels = await Promise.all(ids.map(async (id) => {
    const [info, xml] = await Promise.all([
      getText(`${SITE}/playlist?stream=${id}`).then(parseInitialStream).catch(() => null),
      getText(`${TRITON}/api/livestream?station=${id}&transports=http&version=1.10`).catch(() => ''),
    ]);
    const streams = parseTritonMounts(xml);
    return streams.length ? channel(id, info, streams) : null;
  }));
  return channels.filter(Boolean);
}

// Snapshot (Nov 2026) used until discovery succeeds, or if it fails.
const SNAPSHOT = [
  ['KUSC', null, [['KUSCMP256', 'mp3', 256], ['KUSCMP128', 'mp3', 128], ['KUSCAAC96', 'aac', 96], ['KUSCMP96', 'mp3', 96],
    ['KUSCAAC64', 'aac', 64], ['KUSC', 'mp3', 64], ['KUSCAAC32', 'aac', 32], ['KUSCMP32', 'mp3', 32]]],
  ['CC1_S01', 'Ultimate 101'], ['CC3_S01', 'Movie Magic Radio'], ['CC4_S01', 'The Great Escape'],
  ['CC5_S01', 'Classical Americana'], ['CC6_S01', 'Nuestra Música [Presentado en Español]'],
  ['CC7_S01', 'Nuestra Música [Hosted in English]'], ['CC8_S01', 'Arcade'], ['CC9_S01', 'Glissando'],
];
export const KUSC_FALLBACK = SNAPSHOT.map(([id, name, mounts]) => channel(
  id,
  { name },
  (mounts ?? [[`${id}AAC_96`, 'aac', 96], [`${id}AAC_32`, 'aac', 32]]).map(([mount, codec, bitrate]) => ({
    codec, bitrate, contentType: codec === 'mp3' ? 'audio/mpeg' : 'audio/aacp',
    url: `${TRITON}/api/livestream-redirect/${mount}_SC`,
  })),
));
