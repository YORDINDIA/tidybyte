// Preloaded only by the offline publishing tests. Every fetch terminates here.
import { generateKeyPairSync } from 'node:crypto';
import { writeFileSync } from 'node:fs';

const scenario = JSON.parse(process.env.STORE_SCENARIO);
const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
writeFileSync(process.env.ASC_KEY_PATH, privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 });

globalThis.fetch = async (url, { method, body }) => {
  const { pathname, searchParams } = new URL(url);
  const resource = pathname.split('/').at(-1);
  let data;
  if (method === 'GET') {
    switch (resource) {
      case 'apps':
        data = [{ id: 'app', attributes: { bundleId: searchParams.get('filter[bundleId]') } }];
        break;
      case 'appStoreVersions':
        data = [{ id: 'version', attributes: { platform: 'IOS', versionString: scenario.version, appStoreState: scenario.state } }];
        break;
      case 'builds':
        data = [{ id: scenario.buildId, attributes: { version: scenario.number } }];
        break;
      case 'reviewSubmissions':
        data = [{ id: 'other', attributes: { state: 'COMPLETE' } }];
        if (scenario.draft) data.push({ id: 'draft', attributes: { state: 'READY_FOR_REVIEW' } });
        break;
      case 'appEvents':
        if (searchParams.get('fields[appEvents]').split(',').includes('eventType')) {
          return Response.json({ errors: [{ code: 'INVALID_FIELD', detail: 'eventType' }] }, { status: 400 });
        }
        data = scenario.events;
        break;
      case 'appAssetLibraryRefData':
        if (searchParams.has('limit')) throw new Error('Reference data does not accept a limit');
        data = [{ attributes: { placementProfileGroups: [{ placementProfileGroupId: 'fixture-group' }],
          placementTypes: scenario.types ?? [] } }];
        break;
      case 'assetLibrary':
        data = { id: 'library' };
        break;
      case 'placements':
        return Response.json(scenario.pages[Number(searchParams.get('page') ?? 0)]);
      case 'appStoreVersionLocalizations':
        data = scenario.pages ? [{ id: 'locale', attributes: { locale: 'en-US' } }] : [];
        break;
      case 'appCustomProductPages':
      case 'appStoreVersionExperimentsV2':
        data = [];
        break;
      default:
        throw new Error(`Unexpected GET ${pathname}`);
    }
  } else {
    console.log('WRITE ' + JSON.stringify([method, pathname, JSON.parse(body).data]));
    data = { id: 'new' };
  }
  return Response.json({ data });
};
