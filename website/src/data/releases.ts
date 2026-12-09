import appStore from "./app-store-releases.json";
import macDirect from "./mac-direct-release.json";
import { verifiedMacRelease } from "../lib/mac-release.mjs";

export const MAC_RELEASE = verifiedMacRelease(macDirect);
export const IOS_VERSION = appStore.releases[0].version;
