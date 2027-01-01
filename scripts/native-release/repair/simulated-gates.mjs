// Local simulation only. No listener, token, live routing, external authority or device operation.
import { unlinkSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { digest, id, load, paths, read } from '../control/storage.mjs'
import { saveNew } from '../sign/io.mjs'
import { parseJson, requireThat, seconds, stringify } from '../sign/json.mjs'
import { httpsBinding } from './registration.mjs'
import { createGates, initDeliveries } from './gates.mjs'

function response(status, data) {
  const headers = { 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' }
  if (Buffer.isBuffer(data)) {
    headers['Content-Type'] = 'application/vnd.android.package-archive'
    headers['Content-Length'] = String(data.length)
    return new Response(data, { headers, status })
  }
  headers['Content-Type'] = 'application/json;charset=UTF-8'
  return new Response(stringify({ code: status === 200 ? 0 : status, data }), { headers, status })
}

// Mirror the read protocol against the actual published view, including its checksum and migration marker.
function simulatedRead(root, grantId, authEpoch, { actor, path }) {
  const { state, api, releases } = paths(root)
  const view = load(state)
  if (view.paused || view.authEpoch !== authEpoch ||
    read(join(api, 'migration.ready'), 32).toString() !== authEpoch) return response(503)
  if (actor === 'uninvited' || !view.audience.includes(grantId)) return response(403)
  const manifest = path === '/api/native-updates/stable'
  const sequence = view.current?.sequence
  if (!sequence) return manifest ? response(200) : response(404)
  if (!manifest && path !== '/api/native-updates/stable/' + sequence + '/apk') return response(404)
  const release = join(releases, String(sequence))
  return response(200, manifest ? parseJson(read(join(release, 'manifest.json')))
    : read(join(release, 'app.apk'), 268435456))
}

export async function simulatedGates(input) {
  const { root, roundId, trust, planSha256, inspect, verifyApk, grantId, checkDelivery, now = seconds } = input
  const mode = httpsBinding(input)
  const { authEpoch, instanceId, versions } = await inspect()
  const directory = join(dirname(root), 'deliveries-' + roundId)
  initDeliveries(directory, roundId, mode)
  const readers = [1, 2].map(() => ({ id: id(), bootId: id() }))
  const preflightBootId = id()
  const routesSha256 = digest(readers)
  const { applicationId, apiOrigin, signerSha256, trustEpoch, manifestKeys } = trust
  const configSha256 = digest({ applicationId, apiOrigin, signerSha256, trustEpoch, manifestKeys, ...mode,
    authEpoch, migrationReady: authEpoch, readOnly: true, flyway: false, logsMigrate: false })
  const approvals = new Map()
  let delivered = false
  const gate = createGates({
    ...mode, ...Object.hasOwn(input, 'httpsPolicy') && { httpsPolicy: input.httpsPolicy },
    roundId, trust, planSha256, directory, instanceId, authEpoch, routesSha256, readers, preflightBootId,
  }, {
    inspect, verifyApk, now,
    get(request) {
      if (['device', 'direct'].includes(request.actor)) return null
      if (request.route === 'preflight' && request.path.endsWith('/apk')) return null
      const bootId = request.route === 'preflight' ? preflightBootId
        : request.route === 'balance' ? readers[0].bootId : readers.find(r => r.id === request.route).bootId
      return { bootId, response: simulatedRead(root, grantId, authEpoch, request) }
    },
    preflight(stage) {
      const { current } = load(paths(root).state)
      return {
        roundId, ...mode, stage, ...current, apiOrigin, syntheticOnly: true,
        independent: true, readOnly: true, noDelivery: true, loginHttps: true, updateHttps: true,
        ...stage === 'B' ? { bootId: preflightBootId, installedA: versions[0].fields.apkSha256,
          baselineVerified: true, rejectedFloor: true } : { sameVersion: true },
      }
    },
    inventory: () => ({
      roundId, ...mode, routesSha256, readers: readers.map(r => ({ ...r, configSha256 })),
      oldIsolated: true, drained: true, cacheDisabled: true, privateNetwork: true, noBypass: true,
      deviceBlocked: true, terminalAuthorized: true, rolesSeparated: true,
    }),
    approval: approvalId => approvals.get(approvalId),
    conditions: recipient => ({
      identityVerified: recipient === grantId, invited: true, offline: true, loggedIn: true, draftMatched: true,
      draftUnsubmitted: true, draftBytes: 10, trainingMatched: true, trainingCount: 1,
      syncReconciled: true, unsaved: false, pending: 0,
      activeWrites: false, installSession: false, installedSha256: versions[0].fields.apkSha256, consent: true,
    }),
    async checkDelivery(request) {
      const file = join(dirname(directory), 'request-' + id())
      saveNew(file, stringify(request))
      try { return await checkDelivery(file) } finally { unlinkSync(file) }
    },
    handoff() {
      requireThat(!delivered, '模拟收件人已交付')
      delivered = true
      return 'delivered'
    },
    clearance: () => ({
      ...mode, deliveriesClosed: delivered, copiesIsolated: true, normalMigrated: delivered, anomalyMigrated: delivered,
    }),
  })
  return { ...gate, approve() {
    const approvalId = id()
    const issuedAt = now()
    approvals.set(approvalId, { ...gate.deliveryScope(), grantId, approvalId, emergencyId: id(),
      issuedAt, expiresAt: issuedAt + 600 })
    return approvalId
  } }
}
