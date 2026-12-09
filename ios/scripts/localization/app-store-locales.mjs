// App Store Connect locale shortcodes (not iOS bundle language codes).
// Source: https://developer.apple.com/documentation/appstoreconnectapi/managing-metadata-in-your-app-by-using-locale-shortcodes
export const EXPANSION_LOCALES = Object.freeze({
  'zh-Hant': 'zh-Hant',
  id: 'id',
  vi: 'vi',
  th: 'th',
  tr: 'tr',
  pl: 'pl',
  nl: 'nl-NL',
  uk: 'uk',
  ms: 'ms',
  ro: 'ro',
  cs: 'cs',
  el: 'el',
  sv: 'sv',
  ur: 'ur-PK',
  or: 'or-IN',
  // The existing Spanish app bundle serves both Spanish listings.
  'es-MX': 'es-MX',
});

export const LOCALE_BY_LANGUAGE = Object.freeze({
  en: 'en-US',
  hi: 'hi',
  bn: 'bn-BD',
  ta: 'ta-IN',
  te: 'te-IN',
  mr: 'mr-IN',
  gu: 'gu-IN',
  kn: 'kn-IN',
  ml: 'ml-IN',
  pa: 'pa-IN',
  es: 'es-ES',
  fr: 'fr-FR',
  de: 'de-DE',
  'pt-BR': 'pt-BR',
  it: 'it',
  ja: 'ja',
  ko: 'ko',
  'zh-Hans': 'zh-Hans',
  ru: 'ru',
  ar: 'ar-SA',
  he: 'he',
  ...EXPANSION_LOCALES,
});

export const APP_STORE_LISTING_LANGUAGES = Object.freeze(Object.keys(LOCALE_BY_LANGUAGE));
