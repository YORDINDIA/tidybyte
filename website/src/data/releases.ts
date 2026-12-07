import appStore from "./app-store-releases.json";

export const MAC_VERSION = "1.0.0";
export const MAC_DOWNLOAD_URL = `https://github.com/YORDINDIA/tidybyte/releases/download/mac-v${MAC_VERSION}/Tidybyte-${MAC_VERSION}.dmg`;
export const IOS_VERSION = appStore.releases[0].version;
