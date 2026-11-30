// Advertises the server over mDNS / DNS-SD as _selfhost-radio._tcp so the
// Android app can find it automatically.
//
// mDNS is link-local: it never crosses a router on its own. To reach clients on
// other subnets/VLANs, either
//   - enable an mDNS reflector/gateway on the router (Avahi enable-reflector,
//     UniFi "Multicast DNS", OpenWrt umdns, ...), or
//   - publish the same records in unicast DNS (wide-area DNS-SD); see README.
import os from 'node:os';
import { Bonjour } from 'bonjour-service';

export const SERVICE_TYPE = 'selfhost-radio'; // DNS-SD service names max out at 15 chars

export function advertise(port) {
  if (process.env.MDNS === '0') return () => {};
  const bonjour = new Bonjour();
  const base = os.hostname().replace(/\.local\.?$/, '').replace(/[^A-Za-z0-9-]/g, '-');
  const name = process.env.MDNS_NAME || `Radio on ${base}`;
  const service = bonjour.publish({
    name,
    type: SERVICE_TYPE,
    protocol: 'tcp',
    port,
    // Our own A/AAAA host name. Publishing records for the machine's real
    // hostname collides with the OS's mDNS responder (macOS mDNSResponder,
    // Avahi), which "resolves" the conflict by renaming the computer.
    host: `${base}-radio.local`,
    txt: { path: '/', api: '1' },
  });
  service.on('up', () => console.log(`mDNS: advertising "${name}" as _${SERVICE_TYPE}._tcp on port ${port}`));
  service.on('error', (err) => console.warn(`mDNS error: ${err.message}`));

  return () => new Promise((resolve) => bonjour.unpublishAll(() => { bonjour.destroy(); resolve(); }));
}
