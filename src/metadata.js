// Metadata fetchers. Each returns a normalized "track" object:
//   { title, artist, album, composer, performers, label, category, isMusic,
//     startedAt (ISO), endsAt (ISO|null), raw }
// plus a hint for when to poll next.

const UA = 'Mozilla/5.0 (selfhosted-radio)';

async function getJson(url) {
  const res = await fetch(url, {
    headers: { 'User-Agent': UA, Accept: 'application/json' },
    signal: AbortSignal.timeout(10_000),
  });
  if (!res.ok) throw new Error(`${url} -> HTTP ${res.status}`);
  return res.json();
}

// --- KSGN --------------------------------------------------------------------
// Array, newest first:
// { id, start_time: "2026-11-29 20:53:12" (UTC), channel, cut, artist, title,
//   category: "XSONG"|"SONG"|"XIMAGE"|"XJINGLE"|"PROMO"|"SHOW"|"LID"|..., isrc,
//   listener_count }
const KSGN_MUSIC = new Set(['SONG', 'XSONG']);

function ksgnTime(s) {
  return s ? new Date(s.replace(' ', 'T') + 'Z').toISOString() : null;
}

function ksgnTrack(item) {
  if (!item) return null;
  return {
    id: String(item.id),
    title: item.title || '',
    artist: item.artist || '',
    album: null,
    composer: null,
    performers: null,
    label: null,
    isrc: item.isrc || null,
    category: item.category,
    isMusic: KSGN_MUSIC.has(item.category),
    startedAt: ksgnTime(item.start_time),
    endsAt: null,
    listeners: item.listener_count ?? null,
  };
}

async function fetchKsgn(url) {
  const list = await getJson(url);
  const current = ksgnTrack(list[0]);
  // The newest entry is often a jingle or station ID, so also report the most
  // recent actual song.
  const lastSong = ksgnTrack(list.find((i) => KSGN_MUSIC.has(i.category)));
  return { track: current, lastSong, nextPollMs: 15_000 };
}

// --- KUSC --------------------------------------------------------------------
// { id, summary, start{dateTime}, end{dateTime}, extraInfo: { title, artist,
//   Composer, ALBUM, Record_Company, Soloist, Conductor, Orchestra, Ensemble,
//   media_type, AirStarttime, AirStoptime, ... }, image? }
function kuscTrack(d) {
  if (!d || !d.extraInfo) return null;
  // KUSC sends a literal "N/A" for missing fields; treat it (and blanks) as absent.
  const x = Object.fromEntries(Object.entries(d.extraInfo)
    .map(([k, v]) => [k, typeof v === 'string' ? v.trim() : v])
    .filter(([, v]) => v !== '' && !(typeof v === 'string' && v.toUpperCase() === 'N/A')));
  const performers = ['Soloist', 'Soloists', 'Conductor', 'Orchestra', 'Ensemble', 'Choir', 'Chorus']
    .filter((k) => x[k])
    .map((k) => ({ role: k.toLowerCase(), name: x[k] }));
  const title = x.title || d.summary || '';
  return {
    // The flagship sends an id; the other channels don't, so derive a stable one per airing.
    id: d.id ?? x.MMID ?? x.MM_ID ?? `${d.start?.dateTime}|${title}`,
    title,
    artist: x.artist || '',
    album: x.ALBUM || null,
    composer: x.Composer || null,
    performers: performers.length ? performers : null,
    label: x.Record_Company || null,
    isrc: null,
    category: x.media_type || null,
    // Channels without media_type only air music.
    isMusic: !x.media_type || x.media_type.toLowerCase() === 'song',
    startedAt: x.AirStarttime || d.start?.dateTime || null,
    endsAt: x.AirStoptime || d.end?.dateTime || null,
    image: typeof d.image === 'string' ? d.image : (typeof d.image?.url === 'string' ? d.image.url : null),
  };
}

async function fetchKusc(url) {
  const d = await getJson(url);
  const track = kuscTrack(d);
  // Poll again shortly after the current track is scheduled to end, but never
  // faster than 5s or slower than 30s (so ad-hoc changes are still caught).
  let nextPollMs = 15_000;
  if (track?.endsAt) {
    const untilEnd = Date.parse(track.endsAt) - Date.now() + 2_000;
    nextPollMs = Math.min(30_000, Math.max(5_000, untilEnd));
  }
  return { track, lastSong: track?.isMusic ? track : null, nextPollMs };
}

export const fetchers = { ksgn: fetchKsgn, kusc: fetchKusc };
