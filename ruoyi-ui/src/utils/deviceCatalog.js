import { statusText } from './format.js';

export const VIDEO_PROTOCOL = 'EO_VIDEO_ONLY_V1';
export const MQTT_PROTOCOL = 'LINGYUN_MQTT_V8_6';
export const EO_PROTOCOL = 'EO_EDGE_MQTT_20250826';
export const RADAR_PROTOCOL = 'RADAR_TCP_V3_0_0';
export const COUNTER_PROTOCOL = 'COUNTERMEASURE_TCP_4CH_V2_0';

// 设备详情以服务端能力为准。新建表单和旧版响应只认明确支持的协议。
// 是否收到坐标、是否在线、是否打开 RTK 均不能用来判定设备不支持定位。
export function devicePositionMode(row) {
  if (row?.position_mode !== undefined) {
    return ['AUTO', 'MANUAL'].includes(row.position_mode) ? row.position_mode : 'UNKNOWN';
  }
  const type = row?.device_type_code;
  const protocol = row?.protocol_code;
  if (type === 'adsb_receiver' || [RADAR_PROTOCOL, MQTT_PROTOCOL, 'ADSB_PENDING', 'ADSB_SIMULATOR'].includes(protocol)) return 'AUTO';
  if (type === 'eo' && [EO_PROTOCOL, VIDEO_PROTOCOL].includes(protocol)) return 'MANUAL';
  if (type === 'countermeasure' && protocol === COUNTER_PROTOCOL) return 'MANUAL';
  return 'UNKNOWN';
}

export function positionModeText(mode) {
  if (mode === 'AUTO') return '自动定位';
  if (mode === 'MANUAL') return '人工补录';
  return '定位能力待确认';
}

export function isLiveVideoOnly(row) {
  return row?.device_type_code === 'eo' && row.protocol_code === VIDEO_PROTOCOL
    && row.source_mode === 'live' && row.simulated === false;
}

export function catalogConnectionText(row) {
  if (isLiveVideoOnly(row)) {
    if (row.eo_status_bound === true && row.connectivity === 'OFFLINE' && row.last_heartbeat_at != null) return '心跳超时';
    if (row.connectivity === 'UNKNOWN' && row.eo_status_bound === true) {
      if (row.enabled === false) return '已停用';
      if (row.eo_status_subscribed === true) return '等待心跳';
      if (row.eo_status_subscribed === false) return '等待订阅';
    }
    if (row.connectivity === 'UNKNOWN' && row.eo_status_bound !== true && row.last_heartbeat_at == null) return '心跳未接入';
  }
  return statusText(row.connectivity);
}

export function catalogHealthText(row) {
  if (isLiveVideoOnly(row) && row.health_code === 'UNKNOWN') return '健康未接入';
  return ({ GOOD: '良好', DEGRADED: '一般', BAD: '异常', UNKNOWN: '未知' })[row.health_code] || '未知';
}

export function eoSubscriptionText(row) {
  if (!isLiveVideoOnly(row) || row.eo_status_bound !== true) return '';
  if (row.enabled === false) return '协议 C 已绑定，设备已停用';
  if (row.eo_status_subscribed === true) return '协议 C 已订阅，心跳和镜头朝向以实报为准';
  if (row.eo_status_subscribed === false) return '协议 C 已绑定，等待消息服务订阅成功';
  return '协议 C 已绑定，订阅状态未知';
}

export function catalogChannelText(row) {
  return isLiveVideoOnly(row) && row.eo_status_bound === true ? '视频 + 只读状态' : row.channel;
}

// Default device population shared by catalog, monitoring and commissioning.
export function deviceCatalogParams(filters = {}) {
  return { enabled: true, statistics_scope: true, ...filters };
}

export async function readDevicePages(load, params = {}) {
  const query = { ...params };
  const rows = new Map();
  for (let page = 1; ; page++) {
    const result = await load({ ...query, page, size: 100, sort: 'device_no_asc' });
    const before = rows.size;
    for (const row of result.items || []) rows.set(row.device_id, row);
    const total = result.total ?? rows.size;
    if (rows.size === total) return { items: [...rows.values()], total, truncated: false };
    if (rows.size === before || rows.size > total) throw new Error('设备清单读取不完整，请刷新重试');
  }
}
