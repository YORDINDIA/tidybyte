/**
 * The Buy Me a Coffee tips in App Store Connect: three consumable in-app purchases.
 *
 *   node scripts/publish/publish.mjs iaps [--dry-run]            create or complete the three IAPs
 *   node scripts/publish/publish.mjs iaps --submit [--dry-run]   also submit them for review
 *
 * Idempotent. Each step reads first and writes only what is missing, so a rerun
 * after a failure continues where it stopped. A product ID can never be reused
 * after it is created, so an ID that already exists is completed, never renamed.
 *
 * An IAP is ready to submit when it has a localization, a price schedule,
 * availability, and a review screenshot. The first IAPs of an app must go to
 * review with an app version. Run `--submit` after `prepare` and before
 * `submit`. If Apple refuses the API submission, select the tips on the version
 * page in App Store Connect (In-App Purchases and Subscriptions), then submit.
 */

import { createHash } from 'node:crypto';
import { closeSync, existsSync, openSync, readFileSync, readSync, statSync } from 'node:fs';
import { basename, dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { AscError } from './asc.mjs';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
export const REVIEW_SCREENSHOT = join(ROOT, 'docs', 'appstore', 'iap', 'tip-jar-review.png');

const DESCRIPTION = 'A one-time tip that supports TidyByte.';
const REVIEW_NOTE = 'Optional tip in Settings > Buy Me a Coffee. It unlocks nothing; every feature is free.';

/** Names match the app strings and the StoreKit test configuration (StoreKit/TipJar.storekit). */
export const TIPS = [
  { productId: 'tip.small', name: 'Small Coffee', usd: '0.99' },
  { productId: 'tip.medium', name: 'Medium Coffee', usd: '2.99' },
  { productId: 'tip.large', name: 'Large Coffee', usd: '4.99' },
];

const notFound = (error) => error instanceof AscError && error.status === 404;

async function getOrNull(client, path) {
  try {
    return await client.get(path);
  } catch (error) {
    if (notFound(error)) return null;
    throw error;
  }
}

async function ensureProduct(client, appId, tip, { dryRun, log }) {
  const found = await client.get(
    `/v1/apps/${appId}/inAppPurchasesV2?filter[productId]=${encodeURIComponent(tip.productId)}&limit=1`,
  );
  const existing = found?.data?.[0];
  if (existing) {
    const type = existing.attributes?.inAppPurchaseType;
    if (type !== 'CONSUMABLE') throw new Error(`${tip.productId} exists as ${type}, expected CONSUMABLE. Fix it in App Store Connect.`);
    log(`  ${tip.productId}: exists (${existing.attributes?.state})`);
    return existing;
  }
  if (dryRun) {
    log(`  [dry-run] POST /v2/inAppPurchases  ${tip.productId} CONSUMABLE "${tip.name}"`);
    return null;
  }
  const created = await client.post('/v2/inAppPurchases', {
    data: {
      type: 'inAppPurchases',
      attributes: {
        name: tip.name,
        productId: tip.productId,
        inAppPurchaseType: 'CONSUMABLE',
        reviewNote: REVIEW_NOTE,
        familySharable: false,
      },
      relationships: { app: { data: { type: 'apps', id: appId } } },
    },
  });
  log(`  ${tip.productId}: created`);
  return created.data;
}

async function ensureLocalization(client, iap, tip, { dryRun, log }) {
  const locs = await client.getAll(`/v2/inAppPurchases/${iap.id}/inAppPurchaseLocalizations?limit=50`);
  if (locs.some((l) => l.attributes?.locale === 'en-US')) return log('    localization: ok');
  if (dryRun) return log('    [dry-run] POST /v1/inAppPurchaseLocalizations  en-US');
  await client.post('/v1/inAppPurchaseLocalizations', {
    data: {
      type: 'inAppPurchaseLocalizations',
      attributes: { locale: 'en-US', name: tip.name, description: DESCRIPTION },
      relationships: { inAppPurchaseV2: { data: { type: 'inAppPurchases', id: iap.id } } },
    },
  });
  log('    localization: created (en-US)');
}

async function ensurePrice(client, iap, tip, { dryRun, log }) {
  const schedule = await getOrNull(client, `/v2/inAppPurchases/${iap.id}/iapPriceSchedule`);
  if (schedule?.data) return log('    price schedule: ok');
  const points = await client.getAll(`/v2/inAppPurchases/${iap.id}/pricePoints?filter[territory]=USA&limit=200`);
  const point = points.find((p) => p.attributes?.customerPrice === tip.usd);
  if (!point) throw new Error(`No USA price point of ${tip.usd} for ${tip.productId}.`);
  if (dryRun) return log(`    [dry-run] POST /v1/inAppPurchasePriceSchedules  USD ${tip.usd}, other storefronts equalized`);
  await client.post('/v1/inAppPurchasePriceSchedules', {
    data: {
      type: 'inAppPurchasePriceSchedules',
      relationships: {
        inAppPurchase: { data: { type: 'inAppPurchases', id: iap.id } },
        baseTerritory: { data: { type: 'territories', id: 'USA' } },
        manualPrices: { data: [{ type: 'inAppPurchasePrices', id: '${price-usa}' }] },
      },
    },
    included: [{
      type: 'inAppPurchasePrices',
      id: '${price-usa}',
      attributes: { startDate: null },
      relationships: { inAppPurchasePricePoint: { data: { type: 'inAppPurchasePricePoints', id: point.id } } },
    }],
  });
  log(`    price schedule: created (USD ${tip.usd})`);
}

async function ensureAvailability(client, iap, { dryRun, log }) {
  const availability = await getOrNull(client, `/v2/inAppPurchases/${iap.id}/inAppPurchaseAvailability`);
  if (availability?.data) return log('    availability: ok');
  const territories = await client.getAll('/v1/territories?limit=200');
  if (dryRun) return log(`    [dry-run] POST /v1/inAppPurchaseAvailabilities  ${territories.length} territories`);
  await client.post('/v1/inAppPurchaseAvailabilities', {
    data: {
      type: 'inAppPurchaseAvailabilities',
      attributes: { availableInNewTerritories: true },
      relationships: {
        inAppPurchase: { data: { type: 'inAppPurchases', id: iap.id } },
        availableTerritories: { data: territories.map((t) => ({ type: 'territories', id: t.id })) },
      },
    },
  });
  log(`    availability: created (${territories.length} territories)`);
}

async function ensureScreenshot(client, iap, { dryRun, log }) {
  const shot = await getOrNull(client, `/v2/inAppPurchases/${iap.id}/appStoreReviewScreenshot`);
  if (shot?.data) return log('    review screenshot: ok');
  if (!existsSync(REVIEW_SCREENSHOT)) throw new Error(`Missing ${REVIEW_SCREENSHOT}.`);
  const fileName = basename(REVIEW_SCREENSHOT);
  const fileSize = statSync(REVIEW_SCREENSHOT).size;
  if (dryRun) return log(`    [dry-run] POST /v1/inAppPurchaseAppStoreReviewScreenshots  ${fileName}`);
  const reservation = await client.post('/v1/inAppPurchaseAppStoreReviewScreenshots', {
    data: {
      type: 'inAppPurchaseAppStoreReviewScreenshots',
      attributes: { fileName, fileSize },
      relationships: { inAppPurchaseV2: { data: { type: 'inAppPurchases', id: iap.id } } },
    },
  });
  const id = reservation.data.id;
  const descriptor = openSync(REVIEW_SCREENSHOT, 'r');
  try {
    for (const { method, url, length, offset, requestHeaders } of reservation.data.attributes?.uploadOperations ?? []) {
      const chunk = Buffer.alloc(length);
      readSync(descriptor, chunk, 0, length, offset);
      const headers = Object.fromEntries((requestHeaders ?? []).map((h) => [h.name, h.value]));
      const response = await fetch(url, { method, headers, body: chunk });
      if (!response.ok) throw new Error(`Review screenshot upload failed: HTTP ${response.status}`);
    }
  } finally {
    closeSync(descriptor);
  }
  const checksum = createHash('md5').update(readFileSync(REVIEW_SCREENSHOT)).digest('hex');
  await client.patch(`/v1/inAppPurchaseAppStoreReviewScreenshots/${id}`, {
    data: { type: 'inAppPurchaseAppStoreReviewScreenshots', id, attributes: { uploaded: true, sourceFileChecksum: checksum } },
  });
  log('    review screenshot: uploaded');
}

async function submitForReview(client, iap, tip, { dryRun, log }) {
  const state = iap.attributes?.state;
  if (state !== 'READY_TO_SUBMIT') return log(`    submit: skipped (state ${state})`);
  if (dryRun) return log(`    [dry-run] POST /v1/inAppPurchaseSubmissions  ${tip.productId}`);
  try {
    await client.post('/v1/inAppPurchaseSubmissions', {
      data: {
        type: 'inAppPurchaseSubmissions',
        relationships: { inAppPurchaseV2: { data: { type: 'inAppPurchases', id: iap.id } } },
      },
    });
    log('    submit: submitted with the next app version');
    return true;
  } catch (error) {
    if (!(error instanceof AscError)) throw error;
    log(`    submit: refused by the API (${error.details.map((d) => d.code ?? d.detail).join('; ') || error.status})`);
    return false;
  }
}

export async function cmdIaps({ client, appId, dryRun, submit, log = console.log }) {
  let manual = false;
  for (const tip of TIPS) {
    let iap = await ensureProduct(client, appId, tip, { dryRun, log });
    if (!iap) continue;
    await ensureLocalization(client, iap, tip, { dryRun, log });
    await ensurePrice(client, iap, tip, { dryRun, log });
    await ensureAvailability(client, iap, { dryRun, log });
    await ensureScreenshot(client, iap, { dryRun, log });
    if (submit) {
      iap = (await client.get(`/v2/inAppPurchases/${iap.id}`)).data;
      if ((await submitForReview(client, iap, tip, { dryRun, log })) === false) manual = true;
    }
  }
  if (manual) {
    log('\nManual step: App Store Connect > TidyByte > the editable version > In-App Purchases and Subscriptions >');
    log('select Small Coffee, Medium Coffee and Large Coffee, then run publish:submit.');
  }
}
