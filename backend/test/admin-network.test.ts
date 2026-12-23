import { describe, expect, it } from "vitest";
import { proxyNetworkGuard } from "../src/admin/network.js";

describe("Admin Console: refuse the shared proxy network", () => {
  // The production values (Coolify's `coolify` network, 2026-11-30).
  const guard = proxyNetworkGuard(["10.0.1.0/24", "fdb0:44fd:17a8::/64"]);

  it("refuses other containers on the proxy network, IPv4, IPv6 and IPv4-mapped", () => {
    expect(guard("10.0.1.7")).toBe(true);
    expect(guard("10.0.1.254")).toBe(true);
    expect(guard("::ffff:10.0.1.7")).toBe(true);
    expect(guard("fdb0:44fd:17a8::5")).toBe(true);
    expect(guard("fdb0:44fd:17a8:0:0:0:0:a")).toBe(true);
  });

  it("lets the tunnel in: loopback, the gateway of that network, and other Docker networks", () => {
    expect(guard("127.0.0.1")).toBe(false);
    expect(guard("::1")).toBe(false);
    expect(guard("::ffff:127.0.0.1")).toBe(false);
    expect(guard("10.0.1.1")).toBe(false);
    expect(guard("fdb0:44fd:17a8::1")).toBe(false);
    expect(guard("172.18.0.1")).toBe(false);
    expect(guard("10.0.2.7")).toBe(false);
    expect(guard(undefined)).toBe(false);
  });

  it("never refuses a Docker gateway when the range is wider than the network", () => {
    const wide = proxyNetworkGuard(["10.0.0.0/8"]);
    expect(wide("10.0.1.1")).toBe(false);
    expect(wide("10.0.1.7")).toBe(true);
  });

  it("does nothing without ranges, and ignores ranges it cannot read (never locks the admin out)", () => {
    expect(proxyNetworkGuard([])("10.0.1.7")).toBe(false);
    expect(proxyNetworkGuard(["nonsense", "10.0.1.0/99", "10.0.1.0"])("10.0.1.7")).toBe(false);
  });
});
