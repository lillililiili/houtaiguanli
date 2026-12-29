import { mutation, newIdempotencyKey, queryString, request } from '@/services/apiClient.js';

export const deviceApi = {
  list: params => request({ url: `/v1/devices${queryString(params)}` }),
  options: (params = {}) => request({ url: `/v1/devices/options${queryString(params)}` }),
  mqttOptions: () => request({ url: '/v1/devices/mqtt-options' }),
  onboardingOptions: () => request({ url: '/v1/devices/onboarding-options' }),
  detail: id => request({ url: `/v1/devices/${encodeURIComponent(id)}` }),
  onboard: (body, key = newIdempotencyKey('device-onboard')) => mutation('post', '/v1/devices/onboard', body, { idempotencyKey: key }),
  createLiveVideo: (body, key = newIdempotencyKey('video-device-create')) => mutation('post', '/v1/live-video-devices', body, { idempotencyKey: key }),
  updateLiveVideo: (id, body, key = newIdempotencyKey('video-device-update')) => mutation('put', `/v1/live-video-devices/${encodeURIComponent(id)}`, body, { idempotencyKey: key }),
  updateLiveVideoLocation: (id, body, key = newIdempotencyKey('video-device-location')) => mutation('put', `/v1/live-video-devices/${encodeURIComponent(id)}/location`, body, { idempotencyKey: key }),
  bindLiveVideoStatus: (id, body, key = newIdempotencyKey('video-status-binding')) => mutation('put', `/v1/live-video-devices/${encodeURIComponent(id)}/status-binding`, body, { idempotencyKey: key }),
  update: (id, body, key = newIdempotencyKey('device-update')) => mutation('put', `/v1/devices/${encodeURIComponent(id)}`, body, { idempotencyKey: key }),
  elevation: (id, body) => mutation('put', `/v1/devices/${encodeURIComponent(id)}/elevation`, body),
  remove: (id, body, key = newIdempotencyKey('device-delete')) => mutation('delete', `/v1/devices/${encodeURIComponent(id)}`, body, { idempotencyKey: key }),
  setEnabled: (id, body, key = newIdempotencyKey('device-enabled')) => mutation('patch', `/v1/devices/${encodeURIComponent(id)}/enabled`, body, { idempotencyKey: key }),
  overview: (params = {}) => request({ url: `/v1/device-monitor/overview${queryString(params)}` }),
  catalogOverview: (params = {}) => request({ url: `/v1/devices/overview${queryString(params)}` }),
  information: id => request({ url: `/v1/device-monitor/devices/${encodeURIComponent(id)}/information` }),
  trends: (id, params) => request({ url: `/v1/device-monitor/devices/${encodeURIComponent(id)}/trends${queryString(params)}` }),
  tree: params => request({ url: `/v1/device-monitor/tree${queryString(params)}` }),
  state: id => request({ url: `/v1/devices/${encodeURIComponent(id)}/state` }),
  history: (id, params) => request({ url: `/v1/devices/${encodeURIComponent(id)}/state-history${queryString(params)}` }),
  incidents: params => request({ url: `/v1/device-incidents${queryString(params)}` }),
  recoverIncident: (id, key) => mutation('post', `/v1/device-incidents/${encodeURIComponent(id)}/recovery-checks`, {}, { idempotencyKey: key }),
  rebootIncident: (id, body, key) => mutation('post', `/v1/device-incidents/${encodeURIComponent(id)}/reboot`, body, { idempotencyKey: key }),
  events: params => request({ url: `/v1/device-events${queryString(params)}` }),
  command: id => request({ url: `/v1/device-commands/${encodeURIComponent(id)}` }),
  protocolStatus: id => request({ url: `/v1/devices/${encodeURIComponent(id)}/protocol-status` }),
  endEoTrack: (taskId, key = newIdempotencyKey('eo-track-end')) => mutation('post', `/v1/eo-tracking-tasks/${encodeURIComponent(taskId)}/end`, {}, { idempotencyKey: key }),
  targets: params => request({ url: `/v1/sensing/targets${queryString(params)}` })
};

export const integrationApi = {
  protocols: () => request({ url: '/v1/device-protocols' })
};

export const mqttApi = {
  options: () => request({ url: '/v1/devices/mqtt-options' }),
  scopes: () => request({ url: '/v1/mqtt-brokers/scopes' })
};

export const commissionApi = {
  information: id => request({ url: `/v1/commission-tasks/device-information/${encodeURIComponent(id)}` }),
  list: params => request({ url: `/v1/commission-tasks${queryString(params)}` }),
  get: id => request({ url: `/v1/commission-tasks/${encodeURIComponent(id)}` }),
  create: body => mutation('post', '/v1/commission-tasks', body),
  connect: (id, version) => mutation('post', `/v1/commission-tasks/${encodeURIComponent(id)}/connect`, { version }),
  configure: (id, body) => mutation('put', `/v1/commission-tasks/${encodeURIComponent(id)}/configuration`, body),
  start: (id, version) => mutation('post', `/v1/commission-tasks/${encodeURIComponent(id)}/start`, { version }),
  cancel: (id, version) => mutation('post', `/v1/commission-tasks/${encodeURIComponent(id)}/cancel`, { version }),
  events: (id, params) => request({ url: `/v1/commission-tasks/${encodeURIComponent(id)}/events${queryString(params)}` }),
  report: id => request({ url: `/v1/commission-tasks/${encodeURIComponent(id)}/report` })
};
