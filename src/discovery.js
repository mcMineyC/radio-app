// Discovers a station's stream URLs at runtime, so we pick up changes (e.g.
// new Radiomast stream IDs) without editing code. Two sources:
//   - the <source> tags of the station's own web player (KSGN: 64 kbps), and
//   - TuneIn's public station listing (KSGN s35313: 128 kbps MP3 + AAC/HLS,
//     the same over-the-air feed; KSGN's own pages only offer 64 kbps).

const UA = 'Mozilla/5.0 (selfhosted-radio)';
const HLS_TYPE = 'application/vnd.apple.mpegurl';
const CODECS = {
  'audio/aac': 'aac', 'audio/aacp': 'aac', 'audio/x-aac': 'aac', 'audio/mp4': 'aac',
  'audio/mpeg': 'mp3', 'audio/mp3': 'mp3', 'audio/ogg': 'ogg', 'audio/opus': 'opus',
};

// Parse <source src="..." type="..."> tags, in page order.
export function parseSources(html, baseUrl) {
  const out = [];
  for (const [tag] of html.matchAll(/<source\b[^>]*>/gi)) {
    const src = tag.match(/\bsrc\s*=\s*["']([^"']+)["']/i)?.[1];
    const type = tag.match(/\btype\s*=\s*["']([^"']+)["']/i)?.[1]?.toLowerCase();
    if (!src || (type && !type.startsWith('audio/'))) continue;
    let url;
    try { url = new URL(src, baseUrl); } catch { continue; }
    if (url.protocol !== 'https:' && url.protocol !== 'http:') continue;
    out.push({ url: url.href, contentType: type || 'audio/mpeg' });
  }
  return out;
}

// Open the stream just long enough to read its ICY headers (bitrate), then hang up.
async function probeBitrate(url) {
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), 3_000);
  try {
    const res = await fetch(url, { headers: { 'User-Agent': UA }, signal: ac.signal });
    const br = Number(res.headers.get('icy-br')?.split(',')[0]);
    return Number.isFinite(br) && br > 0 ? br : null;
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
    ac.abort();
  }
}

async function fromPlayerPage(pageUrl, known, onlyHosts) {
  const res = await fetch(pageUrl, {
    headers: { 'User-Agent': UA, Accept: 'text/html' },
    signal: AbortSignal.timeout(10_000),
  });
  if (!res.ok) throw new Error(`${pageUrl} -> HTTP ${res.status}`);
  const sources = parseSources(await res.text(), pageUrl)
    .filter(({ url }) => !onlyHosts || onlyHosts.includes(new URL(url).hostname));
  if (!sources.length) throw new Error(`no usable <source> tags found on ${pageUrl}`);
  return Promise.all(sources.map(async ({ url, contentType }) => ({
    codec: CODECS[contentType] || contentType.replace('audio/', ''),
    bitrate: (await probeBitrate(url)) ?? known.find((s) => s.url === url)?.bitrate ?? null,
    contentType,
    url,
  })));
}

// A station-published alias that redirects to the real stream (e.g.
// ksgn.com/assets/audio/stream/aac/ -> streams.radiomast.io/<uuid>). Follows
// redirects until it reaches `stableHost`, so we store the durable URL rather
// than a short-lived edge server.
async function fromAlias({ url, stableHost, codec }) {
  let current = url;
  for (let hop = 0; hop < 5; hop++) {
    if (new URL(current).hostname === stableHost) {
      return [{
        codec,
        bitrate: await probeBitrate(current),
        contentType: codec === 'aac' ? 'audio/aac' : 'audio/mpeg',
        url: current,
      }];
    }
    const res = await fetch(current, { redirect: 'manual', headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(10_000) });
    const next = res.headers.get('location');
    res.body?.cancel();
    if (!next) break;
    current = new URL(next, current).href;
  }
  throw new Error(`${url} did not lead to ${stableHost}`);
}

// TuneIn's public OPML "Tune" API: { body: [{ url, bitrate, media_type, ... }] }
export function parseTuneIn(json) {
  return (json?.body ?? []).filter((b) => typeof b.url === 'string' && /^https?:/.test(b.url)).map((b) => {
    const codec = String(b.media_type).toLowerCase() === 'aac' ? 'aac' : 'mp3';
    const hls = /\.m3u8(\?|$)/i.test(b.url) || b.is_hls_advanced === 'true';
    return {
      codec,
      bitrate: Number(b.bitrate) || null,
      contentType: hls ? HLS_TYPE : codec === 'aac' ? 'audio/aac' : 'audio/mpeg',
      url: b.url,
    };
  });
}

async function fromTuneIn(id) {
  const url = `https://opml.radiotime.com/Tune.ashx?id=${encodeURIComponent(id)}&render=json&formats=mp3,aac`;
  const res = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(10_000) });
  if (!res.ok) throw new Error(`TuneIn ${id} -> HTTP ${res.status}`);
  const streams = parseTuneIn(await res.json());
  if (!streams.length) throw new Error(`TuneIn ${id}: no streams`);
  return streams;
}

// Highest bitrate first; at equal bitrate AAC before MP3 (better quality per bit).
// Ids are "<codec>-<bitrate>" (e.g. "aac-128"), so /stream/ksgn/aac-128 stays
// stable when the underlying URLs change.
const isHls = (s) => /mpegurl/i.test(s.contentType);

export function finalizeStreams(streams) {
  let unique = [...new Map(streams.map((s) => [s.url, s])).values()];
  // Prefer a plain stream over HLS at the same codec+bitrate: it carries ICY
  // metadata, proxies fully, and plays in every browser.
  unique = unique.filter((s) => !isHls(s)
    || !unique.some((o) => !isHls(o) && o.codec === s.codec && o.bitrate === s.bitrate));
  unique.sort((a, b) => (b.bitrate ?? 0) - (a.bitrate ?? 0)
    || (a.codec === 'aac' ? -1 : 1) - (b.codec === 'aac' ? -1 : 1)
    || Number(isHls(a)) - Number(isHls(b)));
  const seen = {};
  return unique.map((s) => {
    const base = s.bitrate ? `${s.codec}-${s.bitrate}` : s.codec;
    seen[base] = (seen[base] || 0) + 1;
    return { id: seen[base] === 1 ? base : `${base}-${seen[base]}`, ...s };
  });
}

/**
 * config: { pageUrl?, onlyHosts?, tuneInId?, aliases? }. Succeeds if at least
 * one source works.
 */
export async function discoverStreams(config, known = []) {
  const tasks = [];
  if (config.pageUrl) tasks.push(fromPlayerPage(config.pageUrl, known, config.onlyHosts));
  if (config.tuneInId) tasks.push(fromTuneIn(config.tuneInId));
  for (const alias of config.aliases ?? []) tasks.push(fromAlias(alias));
  const results = await Promise.allSettled(tasks);
  const streams = results.flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  for (const r of results) if (r.status === 'rejected') console.warn(`stream discovery: ${r.reason.message}`);
  if (!streams.length) throw new Error('no stream source could be read');
  return finalizeStreams(streams);
}
