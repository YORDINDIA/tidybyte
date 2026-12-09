// An offline, checked-in release record keeps static builds reproducible.
export const MAC_SOURCE_URL = "https://github.com/YORDINDIA/tidybyte/tree/main/macos";

export function verifiedMacRelease(record) {
  if (record?.release === null) return null;
  const { version, sha256, verifiedOn, gatekeeper, cleanInstall, sparkle } = record?.release ?? {};
  if (typeof version !== "string" || !/^\d+\.\d+\.\d+$/.test(version)
      || typeof sha256 !== "string" || !/^[0-9a-f]{64}$/.test(sha256)
      || typeof verifiedOn !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(verifiedOn)
      || !Number.isFinite(Date.parse(verifiedOn)) || new Date(verifiedOn).toISOString().slice(0, 10) !== verifiedOn
      || gatekeeper !== true || cleanInstall !== true || sparkle !== true) {
    throw new Error("Mac download requires a verified Direct release, or release: null");
  }
  return {
    version,
    sha256,
    verifiedOn,
    downloadUrl: `https://github.com/YORDINDIA/tidybyte/releases/download/mac-v${version}/Tidybyte-${version}.dmg`,
  };
}
