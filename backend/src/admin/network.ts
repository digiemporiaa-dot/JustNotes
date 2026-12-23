import { BlockList, isIP } from "node:net";

/**
 * Whether [address] is another container on the shared reverse-proxy network (the `TRUST_PROXY` ranges, i.e.
 * Coolify's `coolify` Docker network), and so must not reach the Admin Console (audit 2026-12-02). The
 * network's gateway (its first address) is allowed: a published port reached through the SSH tunnel can arrive
 * from it. Ranges that cannot be parsed are ignored, so a typo never locks the administrator out.
 */
export function proxyNetworkGuard(ranges: readonly string[]): (address: string | undefined) => boolean {
  const blocked = new BlockList();
  const gateways = new Set<string>();
  for (const range of ranges) {
    const [base, bits] = range.split("/");
    const prefix = Number(bits);
    const family = isIP(base ?? "");
    if (!base || family === 0 || !Number.isInteger(prefix)) continue;
    const type = family === 4 ? "ipv4" : "ipv6";
    if (prefix < 0 || prefix > (family === 4 ? 32 : 128)) continue;
    blocked.addSubnet(base, prefix, type);
    const gateway = firstHost(base, family);
    if (gateway) gateways.add(gateway);
  }
  return (address) => {
    if (!address) return false;
    const plain = address.startsWith("::ffff:") && isIP(address.slice(7)) === 4 ? address.slice(7) : address;
    const family = isIP(plain);
    // Docker gives a network's gateway the first address. With a range wider than the network itself (10.0.0.0/8) that is
    // not the range's first address, and refusing it would lock the administrator out of the tunnel.
    if (family === 4 && plain.endsWith(".1")) return false;
    if (family === 0 || gateways.has(normalise(plain, family))) return false;
    return blocked.check(plain, family === 4 ? "ipv4" : "ipv6");
  };
}

/** The address after the network address, e.g. 10.0.1.0 → 10.0.1.1, fd00:: → fd00::1. */
function firstHost(base: string, family: number): string | null {
  if (family === 4) {
    const n = base.split(".").reduce((acc, part) => acc * 256 + Number(part), 0) + 1;
    return [24, 16, 8, 0].map((shift) => Math.floor(n / 2 ** shift) % 256).join(".");
  }
  const value = ipv6ToBigInt(base);
  return value === null ? null : bigIntToIpv6(value + 1n);
}

function normalise(address: string, family: number): string {
  if (family === 4) return address;
  const value = ipv6ToBigInt(address);
  return value === null ? address : bigIntToIpv6(value);
}

function ipv6ToBigInt(address: string): bigint | null {
  const [head = "", tail] = address.split("::");
  const left = head ? head.split(":") : [];
  const right = tail ? tail.split(":") : [];
  if (tail === undefined && left.length !== 8) return null;
  const groups = [...left, ...Array<string>(8 - left.length - right.length).fill("0"), ...right];
  if (groups.length !== 8) return null;
  return groups.reduce((acc, g) => (acc << 16n) + BigInt(parseInt(g || "0", 16)), 0n);
}

function bigIntToIpv6(value: bigint): string {
  const groups: string[] = [];
  for (let i = 7; i >= 0; i--) groups.push(((value >> BigInt(i * 16)) & 0xffffn).toString(16));
  return groups.join(":");
}
