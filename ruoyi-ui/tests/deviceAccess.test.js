import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { createApp, nextTick } from 'vue';
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus';
import DevicesView from '@/views/operations/DevicesView.vue';
import { deviceApi, integrationApi, mqttApi } from '@/api/devices.js';
import { adsbReceiversApi, weatherSensorsApi } from '@/api/externalInterfaces.js';

vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }) }));
const permissions = vi.hoisted(() => ({ operate: true, connections: true, editConnections: true, user: null }));
vi.mock('@/stores/auth.js', () => ({ useAuthStore: () => ({ get user() { return permissions.user; }, hasMenu: () => false, hasPermission: code => code === 'interfaces.op' ? permissions.connections && permissions.editConnections : code === 'interfaces.read' ? permissions.connections : code !== 'devices.op' || permissions.operate }) }));
vi.mock('@/api/devices.js', () => ({
  deviceApi: { list: vi.fn(), options: vi.fn(), onboardingOptions: vi.fn(), overview: vi.fn(), catalogOverview: vi.fn(), detail: vi.fn(), protocolStatus: vi.fn(), onboard: vi.fn(), update: vi.fn(), setEnabled: vi.fn(), createLiveVideo: vi.fn(), updateLiveVideo: vi.fn(), bindLiveVideoStatus: vi.fn(), updateLiveVideoLocation: vi.fn() },
  integrationApi: { protocols: vi.fn() },
  mqttApi: { options: vi.fn(), scopes: vi.fn(), list: vi.fn(), create: vi.fn(), update: vi.fn(), setEnabled: vi.fn() }
}));
vi.mock('@/api/externalInterfaces.js', () => ({
  weatherSensorsApi: { get: vi.fn(), create: vi.fn(), update: vi.fn() },
  adsbReceiversApi: { get: vi.fn(), create: vi.fn(), update: vi.fn(), unmatchedStations: vi.fn().mockResolvedValue({ stations: [] }) }
}));
vi.mock('@/api/automationRules.js', () => ({ automationRuleApi: {
  flightAvoidance: vi.fn().mockResolvedValue(null), deviceFlightDistance: vi.fn().mockResolvedValue(null)
} }));
vi.mock('element-plus', async original => ({ ...await original(), ElMessage: { success: vi.fn(), error: vi.fn() }, ElMessageBox: { prompt: vi.fn(), confirm: vi.fn().mockResolvedValue('confirm') } }));
let app, host;
async function settle() { for (let i = 0; i < 25; i++) { await Promise.resolve(); await nextTick(); } }
const button = text => [...document.querySelectorAll('button')].find(el => el.textContent.trim() === text);
const dialog = () => document.querySelector('.device-access-dialog');
async function click(text) { const el = button(text); expect(el, text).toBeTruthy(); el.click(); await settle(); }
async function fill(label, value) {
  const item = [...dialog().querySelectorAll('.el-form-item')].find(el => el.querySelector('label')?.textContent === label);
  const input = item.querySelector('input'); input.value = value; input.dispatchEvent(new Event('input', { bubbles: true })); await settle();
}
async function choose(label, value) {
  const item = [...dialog().querySelectorAll('.el-form-item')].find(el => el.querySelector('label')?.textContent === label);
  item.querySelector('.el-select').click(); await settle();
  const option = [...document.querySelectorAll('.el-select-dropdown__item')].find(el => el.textContent === value);
  expect(option).toBeTruthy(); option.click(); await settle();
}
async function mount() { host = document.createElement('div'); document.body.append(host); app = createApp(DevicesView); app.component('router-link',{template:'<a><slot /></a>'}); app.use(ElementPlus); app.mount(host); await settle(); }
beforeEach(() => {
  vi.clearAllMocks(); permissions.operate = true; permissions.connections = true; permissions.editConnections = true;
  permissions.user = null;
  deviceApi.list.mockResolvedValue({ items: [], total: 0, page: 1, size: 10 });
  deviceApi.options.mockResolvedValue({ types: [], channels: [], regions: [], vendors: [] });
  deviceApi.overview.mockResolvedValue({ total: 0 });
  deviceApi.catalogOverview.mockResolvedValue({ total: 0 });
  deviceApi.onboardingOptions.mockResolvedValue({ manual_radar_simulation_allowed: true });
  deviceApi.detail.mockResolvedValue({ device: { device_id: 'new-1', version: 1 } });
  deviceApi.onboard.mockResolvedValue({ device: { device_id: 'new-1' } });
  deviceApi.createLiveVideo.mockResolvedValue({ device: { device_id: 'video-1' } });
  integrationApi.protocols.mockResolvedValue([
    ['LINGYUN_MQTT_V8_6', 'MQTT'], ['RADAR_TCP_V3_0_0', '雷达 TCP'], ['EO_EDGE_MQTT_20250826', '光电 MQTT'], ['COUNTERMEASURE_TCP_4CH_V2_0', '四通道 TCP'], ['EO_VIDEO_ONLY_V1', '真实光电（仅视频）']
  ].map(([protocol_code, name]) => ({ protocol_code, name, version: '1' })));
  mqttApi.options.mockResolvedValue([{ broker_id: 'b1', name: '东区连接', source_mode: 'live', owner_org_id: 'org1', district_id: 'd1', enabled: true }]);
  mqttApi.scopes.mockResolvedValue([{ org_id: 'org1', org_name: '单位', district_id: 'd1', district_name: '东区' }]);
  mqttApi.list.mockResolvedValue([]);
  weatherSensorsApi.create.mockResolvedValue({ device_id: 'weather-1' });
});
afterEach(async () => {
  app?.unmount();
  // Element Plus releases the dialog scroll lock 200 ms after unmount.
  await new Promise(resolve => setTimeout(resolve, 220));
  host?.remove(); document.body.innerHTML = '';
});

it.each([false, true])('单位设备管理独立概览和操作边界：%s', async operate => {
  permissions.user = { user_type: 'FRONTEND', management_context: { mode: 'UNIT', org_id: 'org1' } };
  permissions.operate = operate; permissions.connections = false;
  mqttApi.scopes.mockResolvedValue([{ org_id: 'org1', org_name: '本单位', district_id: 'd1', district_name: '东区' }, { org_id: 'foreign', org_name: '其他单位', district_id: 'd2', district_name: '西区' }]);
  await mount();
  expect(deviceApi.catalogOverview).toHaveBeenCalledTimes(1);
  expect(deviceApi.overview).not.toHaveBeenCalled();
  if (!operate) { expect(button('接入设备').disabled).toBe(true); expect(deviceApi.onboard).not.toHaveBeenCalled(); return; }
  await click('接入设备');
  expect(dialog().textContent).not.toContain('天气传感器');
  await click('雷达'); await choose('所属单位 / 区域', '本单位 / 东区');
  expect([...document.querySelectorAll('.el-select-dropdown__item')].map(el => el.textContent)).not.toContain('其他单位 / 西区');
  expect(weatherSensorsApi.create).not.toHaveBeenCalled();
});

it.each([
  { type: 'adsb_receiver', simulated: false, operate: true, unit: false, allowed: true },
  { type: 'adsb_receiver', simulated: false, operate: false, unit: false, allowed: false },
  { type: 'adsb_receiver', simulated: false, operate: true, unit: true, allowed: false },
  { type: 'adsb_receiver', simulated: true, operate: true, unit: false, allowed: true },
  { type: 'weather_sensor', simulated: false, operate: true, unit: false, allowed: false }
])('台账启用 $type 模拟=$simulated 操作权限=$operate 单位管理=$unit', async ({ type, simulated, operate, unit, allowed }) => {
  permissions.operate = operate;
  if (unit) permissions.user = { user_type: 'FRONTEND', management_context: { mode: 'UNIT', org_id: 'org1' } };
  const id = `${type}-${simulated ? 'sim' : 'real'}`;
  const row = { device_id: id, device_no: id, device_type_code: type, enabled: false, simulated, version: 8 };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row });
  ElMessageBox.prompt.mockResolvedValue({ value: '  联调验证  ' });
  await mount();
  expect(button('启用').disabled).toBe(!allowed);
  await click('启用');
  if (!allowed) {
    expect(ElMessageBox.prompt).not.toHaveBeenCalled();
    expect(deviceApi.setEnabled).not.toHaveBeenCalled();
    return;
  }
  if (!simulated) {
    const [message] = ElMessageBox.prompt.mock.calls[0];
    expect(message).toContain('最近收到数据');
    expect(message).toContain('航班避让');
  }
  expect(deviceApi.setEnabled).toHaveBeenCalledTimes(1);
  expect(deviceApi.setEnabled).toHaveBeenCalledWith(id, { enabled: true, version: 8, reason: '联调验证' });
});

it('真实 ADS-B 停用前说明影响，取消后不提交', async () => {
  const row = { device_id: 'station-2', device_no: 'RX-002', device_type_code: 'adsb_receiver', enabled: true, simulated: false, version: 9 };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row });
  ElMessageBox.prompt.mockRejectedValueOnce('cancel');
  await mount();
  await click('停用');
  expect(ElMessageBox.prompt.mock.calls[0][0]).toContain('不再用于地图显示和航班避让检查');
  expect(deviceApi.setEnabled).not.toHaveBeenCalled();
});

it('ADS-B 允许无坐标登记，识别码与接收范围独立保存', async () => {
  adsbReceiversApi.create.mockResolvedValue({ device_id: 'station-1' });
  await mount(); await click('接入设备'); await click('ADS-B 航班接收机');
  expectPositionLocked();
  await fill('设备编号', 'ADS-1'); await fill('设备名称', '测试接收机');
  await choose('所属单位 / 区域', '单位 / 东区');
  const guid = dialog().querySelector('#adsb-station-guid');
  guid.value = '0123456789abcdef'; guid.dispatchEvent(new Event('input', { bubbles: true })); await settle();
  await click('保存接入配置');
  const body = adsbReceiversApi.create.mock.calls[0][0];
  expect(body).toMatchObject({ station_guid: '0123456789abcdef', receive_range_km: 350 });
  expectNoLocation(body);
});

it.each([true, false])('ADS-B 修改设备名称不覆盖站址，模拟=%s', async simulated => {
  const row = { device_id: 'station-1', device_no: 'ADS-1', name: '测试接收机', device_type_code: 'adsb_receiver', simulated,
    longitude: 111.7, latitude: 28.4, coordinate_system: 'WGS-84', version: 6 };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row });
  adsbReceiversApi.get.mockResolvedValue({ ...row, coordinate_system: undefined, station_guid: '0123456789abcdef',
    receive_range_km: 280, owner_org_id: 'org1', district_id: 'd1' });
  adsbReceiversApi.update.mockResolvedValue(row);
  await mount(); await click('编辑');
  expectPositionLocked();
  expect(dialog().textContent).toContain('111.7');
  await fill('设备名称', '新名称'); await click('保存');
  const body = adsbReceiversApi.update.mock.calls[0][1];
  expect(body).toMatchObject({ station_guid: '0123456789abcdef', receive_range_km: 280, version: 6, name: '新名称' });
  expectNoLocation(body);
});

it('台账类型筛选提交后端返回的代码，不能把中文名称当作代码', async () => {
  deviceApi.options.mockResolvedValue({ types: ['反制', '光电'], type_options: [
    { code: 'countermeasure', name: '反制' }, { code: 'eo', name: '光电' }
  ], channels: [], regions: [], vendors: [] });
  await mount();
  const item = [...host.querySelectorAll('.device-filters .el-form-item')].find(el => el.querySelector('label')?.textContent === '设备类型');
  for (const [label, code] of [['反制', 'countermeasure'], ['光电', 'eo'], ['天气传感器', 'weather_sensor']]) {
    item.querySelector('.el-select').click(); await settle();
    const option = [...document.querySelectorAll('.el-select-dropdown__item')].find(el => el.textContent === label);
    expect(option).toBeTruthy(); option.click(); await settle();
    await click('查询');
    expect(deviceApi.list).toHaveBeenLastCalledWith(expect.objectContaining({ type_code: code, page: 1 }));
  }
  await click('重置');
  expect(deviceApi.list).toHaveBeenLastCalledWith(expect.objectContaining({ type_code: '' }));
});

it('统一入口，选择类型前不显示 TCP 参数，切换后只显示相应协议字段', async () => {
  await mount(); expect(button('登记天气传感器')).toBeUndefined(); expect(button('MQTT 连接')).toBeUndefined();
  await click('接入设备'); expect(dialog().textContent).not.toContain('设备地址');
  await click('雷达'); expect(dialog().textContent).toContain('设备地址');
  await fill('设备名称', '保留名称'); await fill('设备地址', '192.0.2.20');
  await click('光电设备'); expect(dialog().textContent).not.toContain('设备地址'); expect(dialog().textContent).toContain('真实光电（仅视频）');
  await click('天气传感器'); expect(dialog().textContent).toContain('协议待确认'); expect(dialog().textContent).not.toContain('边缘中心 ID');
  expect([...dialog().querySelectorAll('input')].some(el => el.value === '保留名称')).toBe(true);
  await click('雷达'); expect([...dialog().querySelectorAll('input')].some(el => el.value === '192.0.2.20')).toBe(false);
});
it('接入设备只展示已开放的七类设备类型（含 ADS-B 航班接收机）', async () => {
  await mount(); await click('接入设备');
  expect([...dialog().querySelectorAll('.access-type')].map(el => el.textContent.trim())).toEqual([
    '雷达', '光电设备', '四通道反制设备', '天气传感器', 'ADS-B 航班接收机', '5G-A', 'TDOA'
  ]);
  for (const hiddenType of ['AOA', '协议破解', 'RemoteID', '诱骗', '干扰', '驱鸟炮']) {
    expect(dialog().textContent).not.toContain(hiddenType);
  }
});
it('天气传感器提交档案接口，不调用普通设备接入', async () => {
  await mount(); await click('接入设备'); await click('天气传感器');
  await fill('设备编号', 'WX-002'); await fill('设备名称', '气象站'); await choose('所属单位 / 区域', '单位 / 东区');
  await click('保存档案');
  expect(weatherSensorsApi.create).toHaveBeenCalledWith(expect.objectContaining({ device_no: 'WX-002', name: '气象站', owner_org_id: 'org1', district_id: 'd1' }));
  expect(deviceApi.onboard).not.toHaveBeenCalled();
});
it('真实光电只提交设备档案和归属，不提交控制连接或猜测位置', async () => {
  await mount(); await click('接入设备'); await click('光电设备');
  await fill('设备编号', 'FIELD-EO'); await fill('设备名称', '现场视频');
  await choose('所属单位 / 区域', '单位 / 东区');
  expect(dialog().textContent).not.toContain('设备地址');
  expect(dialog().textContent).not.toContain('边缘中心 ID');
  expect(dialog().textContent).not.toContain('安装经度');
  await click('保存接入配置');
  expect(deviceApi.createLiveVideo).toHaveBeenCalledWith({ device_no: 'FIELD-EO', name: '现场视频',
    vendor: null, model: null, address: null, owner_org_id: 'org1', district_id: 'd1', version: null }, expect.any(String));
  expect(deviceApi.onboard).not.toHaveBeenCalled();
  expect(mqttApi.options).not.toHaveBeenCalled();
});

it('只有真实仅视频光电的未知状态才提示未接入，保留明确状态、健康和其他设备的原始口径', async () => {
  const base = { device_type_code: 'eo', source_mode: 'live', simulated: false, protocol_code: 'EO_VIDEO_ONLY_V1',
    connectivity: 'UNKNOWN', health_code: 'UNKNOWN', enabled: true, channel: '仅视频' };
  const items = [{}, { connectivity: 'OFFLINE', health_code: 'BAD' }, { protocol_code: 'EO_EDGE_MQTT_20250826' },
    { simulated: true }, { source_mode: 'replay' }, { protocol_code: undefined }, { last_heartbeat_at: 1000, health_code: 'GOOD' }]
    .map((patch, i) => ({ ...base, ...patch, device_id: 'd' + i, device_no: 'test-' + i, name: '光电' + i }));
  deviceApi.list.mockResolvedValue({ items, total: items.length, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: items[0] });
  await mount();
  const rows = [...host.querySelectorAll('.el-table__body-wrapper tr.el-table__row')];
  const status = rows.map(row => row.querySelector('.el-tag')?.parentElement.textContent.trim());
  expect(status).toEqual(['心跳未接入健康未接入', '离线异常', '未知未知', '未知未知', '未知未知', '未知未知', '未知良好']);
  expect(host.querySelector('.preview-identity .el-tag')?.textContent).toBe('心跳未接入');
});

async function mountVideo(patch = {}) {
  permissions.user ||= { user_type: 'BACKEND' };
  const row = { device_id: 'video-1', device_no: 'V1', name: '光电', version: 3, enabled: true,
    device_type_code: 'eo', source_mode: 'live', simulated: false, protocol_code: 'EO_VIDEO_ONLY_V1',
    connectivity: 'UNKNOWN', health_code: 'UNKNOWN', eo_status_bound: false, eo_status_subscribed: false, ...patch };
  deviceApi.list.mockImplementation(async () => ({ items: [{ ...row }], total: 1, page: 1, size: 10 }));
  deviceApi.detail.mockImplementation(async () => ({ device: { ...row } }));
  await mount();
  return row;
}
it.each(['AUTO', 'UNKNOWN', 'other', null])('光电定位方式 %s 禁止补录且不影响只读状态入口', async position_mode => {
  await mountVideo({ position_mode });
  expect(button('录入安装坐标')).toBeUndefined();
  expect(button('绑定只读状态')).toBeTruthy();
  expect(host.querySelector('.catalog-preview').textContent).toContain(position_mode === 'AUTO' ? '自动定位' : '定位能力待确认');
});

it('光电详情变为自动定位后，关闭未提交的手填草稿', async () => {
  const row = await mountVideo({ position_mode: 'MANUAL' });
  await click('录入安装坐标');
  await fillLocation('117.2', '30');
  row.position_mode = 'AUTO';
  await click('刷新信息');
  expect(button('保存坐标')).toBeUndefined();
  expect(button('录入安装坐标')).toBeUndefined();
  expect(deviceApi.updateLiveVideoLocation).not.toHaveBeenCalled();
});
const locationInputs = () => [...document.querySelectorAll('.eo-location-dialog input')];
async function fillLocation(longitude, latitude) {
  const inputs = locationInputs();
  expect(inputs.length).toBe(2);
  [longitude, latitude].forEach((value, index) => {
    inputs[index].value = value;
    inputs[index].dispatchEvent(new Event('input', { bubbles: true }));
  });
  await settle();
}

it('仅视频光电按版本保存安装位置，不提交媒体、连接、绑定或其他资料', async () => {
  const row = await mountVideo({ version: 0, eo_status_bound: true });
  await click('录入安装坐标');
  expect(locationInputs().map(e => e.value)).toEqual(['', '']);
  expect(button('保存坐标').disabled).toBe(true);
  for (const pair of [['', '23'], ['120', ''], ['-181', '23'], ['102', '90.1'], ['1e1', '23'], ['1.00000001', '23']]) {
    await fillLocation(...pair);
    expect(button('保存坐标').disabled).toBe(true);
  }
  expect(button('清除已存坐标')).toBeUndefined();
  await fillLocation('120.1234567', '0');
  deviceApi.updateLiveVideoLocation.mockImplementationOnce(async () => {
    Object.assign(row, { longitude: 120.1234567, latitude: 0, coordinate_system: 'WGS-84', version: 1 });
    return { device: { ...row } };
  });
  button('保存坐标').click(); button('保存坐标').click(); await settle();
  expect(deviceApi.updateLiveVideoLocation).toHaveBeenCalledTimes(1);
  expect(deviceApi.updateLiveVideoLocation).toHaveBeenCalledWith('video-1', { longitude: 120.1234567, latitude: 0, coordinate_system: 'WGS-84', version: 0 });
  expect(deviceApi.detail).toHaveBeenCalledTimes(2);
  expect(button('修改安装坐标')).toBeTruthy();
  expect(deviceApi.bindLiveVideoStatus).not.toHaveBeenCalled();
  expect(deviceApi.updateLiveVideo).not.toHaveBeenCalled();
  expect(deviceApi.update).not.toHaveBeenCalled();
  expect(deviceApi.protocolStatus).not.toHaveBeenCalled();
  expect(ElMessage.success).toHaveBeenCalledTimes(1);
});

it('原坐标基准未声明时不回填，台账版本变化后阻止提交', async () => {
  const row = await mountVideo({ longitude: 111.4, latitude: 30.2, coordinate_system: null });
  await click('修改安装坐标');
  expect(locationInputs().map(e => e.value)).toEqual(['', '']);
  expect(button('保存坐标').disabled).toBe(true);
  await fillLocation('120.2', '35.4');
  expect(button('保存坐标').disabled).toBe(false);
  row.version++;
  await click('刷新信息');
  expect(button('保存坐标').disabled).toBe(true);
  expect(deviceApi.updateLiveVideoLocation).not.toHaveBeenCalled();
});

it('清空文本不删除已存坐标，明确清除后若结果不明只读回台账', async () => {
  const row = await mountVideo({ longitude: 112, latitude: 31.2, coordinate_system: 'WGS84' });
  await click('修改安装坐标');
  expect(locationInputs().map(e => e.value)).toEqual(['112', '31.2']);
  await fillLocation('', '');
  expect(button('保存坐标').disabled).toBe(true);
  ElMessageBox.confirm.mockRejectedValueOnce('cancel');
  await click('清除已存坐标');
  expect(deviceApi.updateLiveVideoLocation).not.toHaveBeenCalled();
  deviceApi.updateLiveVideoLocation.mockImplementationOnce(async () => {
    Object.assign(row, { longitude: null, latitude: null, version: 4 });
    throw Object.assign(new Error('synthetic private detail'), { status: 0, code: 'TIMEOUT' });
  });
  await click('清除已存坐标');
  expect(deviceApi.updateLiveVideoLocation).toHaveBeenCalledTimes(1);
  expect(deviceApi.updateLiveVideoLocation).toHaveBeenCalledWith('video-1', { longitude: null, latitude: null, clear: true, version: 3 });
  expect(ElMessage.success).not.toHaveBeenCalled();
  expect(ElMessage.error).toHaveBeenCalledWith(expect.stringContaining('未确认'));
  expect(ElMessage.error.mock.calls.flat().join('')).not.toContain('synthetic private detail');
  expect(button('录入安装坐标')).toBeTruthy();
});

it('明确清除后服务端省略空坐标字段，按同设备的新版本确认结果', async () => {
  const row = await mountVideo({ longitude: 110, latitude: 30, coordinate_system: 'WGS-84' });
  await click('修改安装坐标');
  deviceApi.updateLiveVideoLocation.mockImplementationOnce(async () => {
    delete row.longitude;
    delete row.latitude;
    row.version++;
    return { device: { ...row } };
  });
  await click('清除已存坐标');
  expect(ElMessage.success).toHaveBeenCalledWith('安装坐标已清除');
  expect(button('录入安装坐标')).toBeTruthy();
  expect(button('绑定只读状态')).toBeTruthy();
});

it.each([
  ['设备不符', { device_id: 'other' }], ['版本未更新', { version: 3 }],
  ['摘要与详情坐标冲突', { longitude: 101 }], ['坐标系不符', { coordinate_system: 'BD-09' }]
])('位置回执%s时只重读，不误报保存成功', async (_, mismatch) => {
  const row = await mountVideo();
  const location = { latitude: 30, longitude: 110, coordinate_system: 'WGS-84' };
  deviceApi.updateLiveVideoLocation.mockResolvedValueOnce({ ...location, device: { ...row, ...location, version: 4, ...mismatch } });
  await click('录入安装坐标');
  await fillLocation('110', '30');
  await click('保存坐标');
  expect(ElMessage.success).not.toHaveBeenCalled();
  expect(ElMessage.error).toHaveBeenCalledWith(expect.stringContaining('未确认'));
  expect(deviceApi.detail).toHaveBeenCalledTimes(2);
  expect(deviceApi.updateLiveVideoLocation).toHaveBeenCalledTimes(1);
});

async function fillStatus(...values) {
  const fields = [...document.querySelectorAll('.eo-status-binding input')];
  expect(fields.length).toBe(3);
  values.forEach((value, index) => {
    fields[index].value = value;
    fields[index].dispatchEvent(new Event('input', { bubbles: true }));
  });
  await settle();
}
it('真实光电须手填三项编号，状态绑定成功后仍须等订阅，不编辑视频或请求连接资料', async () => {
  const row = await mountVideo();
  await click('绑定只读状态');
  expect([...document.querySelectorAll('.eo-status-binding input')].map(el => el.value)).toEqual(['', '', '']);
  expect(button('确认绑定').disabled).toBe(true);
  await fillStatus('bad/value', 'EDGE-A', 'DEVICE-A');
  expect(button('确认绑定').disabled).toBe(true);
  await fillStatus('SERVICE-A', 'EDGE-A', 'DEVICE-A');
  deviceApi.bindLiveVideoStatus.mockImplementationOnce(async () => {
    Object.assign(row, { eo_status_bound: true, version: 4 });
    return { device: { ...row } };
  });
  await click('确认绑定');
  expect(deviceApi.bindLiveVideoStatus).toHaveBeenCalledWith('video-1', {
    version: 3, bound: true, broker_id: 'SERVICE-A', edge_id: 'EDGE-A', external_device_id: 'DEVICE-A'
  });
  expect(host.querySelector('.preview-identity .el-tag').textContent).toBe('等待订阅');
  expect(host.textContent).toContain('视频 + 只读状态');
  expect(button('解除状态绑定')).toBeTruthy();
  expect(deviceApi.updateLiveVideo).not.toHaveBeenCalled();
  expect(mqttApi.options).not.toHaveBeenCalled();
  expect(deviceApi.protocolStatus).not.toHaveBeenCalled();
});

it('已停用的设备可解除状态绑定，操作超时后只重新读取，不重发、不显示原始错误', async () => {
  const row = await mountVideo({ enabled: false, eo_status_bound: true });
  await click('解除状态绑定');
  expect(document.querySelectorAll('.eo-status-binding input').length).toBe(0);
  deviceApi.bindLiveVideoStatus.mockImplementationOnce(async () => {
    Object.assign(row, { eo_status_bound: false, version: 4 });
    throw Object.assign(new Error('synthetic private detail'), { code: 'TIMEOUT', status: 0 });
  });
  await click('确认解除');
  expect(deviceApi.bindLiveVideoStatus).toHaveBeenCalledWith('video-1', { version: 3, bound: false });
  expect(deviceApi.bindLiveVideoStatus).toHaveBeenCalledTimes(1);
  expect(deviceApi.detail).toHaveBeenCalledTimes(2);
  expect(ElMessage.success).not.toHaveBeenCalled();
  expect(ElMessage.error).toHaveBeenCalledWith(expect.stringContaining('未确认'));
  expect(ElMessage.error.mock.calls.flat().join('')).not.toContain('synthetic private detail');
  expect(button('绑定只读状态').disabled).toBe(true);
});

it('弹窗期间台账版本变化不得覆盖新的配置', async () => {
  const row = await mountVideo({ version: 0 });
  await click('绑定只读状态');
  await fillStatus('SERVICE-A', 'EDGE-A', 'DEVICE-A');
  expect(button('确认绑定').disabled).toBe(false);
  row.version = 1;
  await click('刷新信息');
  expect(button('确认绑定').disabled).toBe(true);
  expect(document.querySelector('.eo-status-binding').textContent).toContain('资料已变化');
  expect(deviceApi.bindLiveVideoStatus).not.toHaveBeenCalled();
});

it('编号非法或超长时不可提交，连续点击只发送一次，拒绝原因不回显原始内容', async () => {
  await mountVideo();
  await click('绑定只读状态');
  for (const ids of [['A'.repeat(37), 'B', 'C'], ['A', 'B'.repeat(65), 'C'], ['A', 'B', 'C'.repeat(33)], ['A', 'B..C', 'D']]) {
    await fillStatus(...ids);
    expect(button('确认绑定').disabled).toBe(true);
  }
  await fillStatus('A'.repeat(36), 'B'.repeat(64), 'C'.repeat(32));
  let reject;
  deviceApi.bindLiveVideoStatus.mockReturnValueOnce(new Promise((_, fail) => { reject = fail; }));
  button('确认绑定').click();
  button('确认绑定').click();
  await settle();
  expect(deviceApi.bindLiveVideoStatus).toHaveBeenCalledTimes(1);
  reject({ code: 'VIDEO_STATUS_BROKER_UNAVAILABLE', status: 422, message: 'synthetic private detail' });
  await settle();
  expect(ElMessage.error).toHaveBeenCalledWith(expect.stringContaining('消息服务不可用'));
  expect(ElMessage.error.mock.calls.flat().join('')).not.toContain('synthetic private detail');
  expect(button('确认绑定').disabled).toBe(false);
});

it.each([
  ['无操作权限', {}, false, false], ['单位管理员', {}, true, true], ['模拟设备', { simulated: true }, true, false],
  ['普通前台', {}, true, false, 'FRONTEND'],
  ['回放', { source_mode: 'replay' }, true, false], ['非视频', { protocol_code: 'EO_EDGE_MQTT_20250826' }, true, false],
  ['绑定字段缺失', { eo_status_bound: undefined }, true, false]
])('隐藏不允许的只读绑定入口 %s', async (_, patch, operate, unit, userType = 'BACKEND') => {
  permissions.operate = operate;
  permissions.user = unit ? { user_type: 'FRONTEND', management_context: { mode: 'UNIT', org_id: 'org1' } } : { user_type: userType };
  await mountVideo(patch);
  expect(button('绑定只读状态')).toBeUndefined();
  expect(button('解除状态绑定')).toBeUndefined();
  if (!Object.hasOwn(patch, 'eo_status_bound')) {
    expect(button('录入安装坐标')).toBeUndefined();
    expect(button('修改安装坐标')).toBeUndefined();
  }
});

it('单位后台清楚说明仅视频登记需平台管理员且不提交', async () => {
  permissions.user = { user_type: 'FRONTEND', management_context: { mode: 'UNIT', org_id: 'org1' } };
  await mount(); await click('接入设备'); await click('光电设备');
  expect(dialog().textContent).toContain('登记和资料维护由平台管理员办理');
  expect(button('保存接入配置').disabled).toBe(true);
  expect(deviceApi.createLiveVideo).not.toHaveBeenCalled();
});

it.each(['5G-A', 'TDOA'])('%s 沿用演示环境，不手动登记或新增 MQTT 连接', async type => {
  await mount(); await click('接入设备'); await click(type);
  expect(dialog().textContent).toContain('此类型沿用现有演示配置');
  expect(dialog().textContent).toContain('若缺少模拟设备或上报，请检查演示环境');
  expect(dialog().querySelectorAll('.el-form-item')).toHaveLength(0);
  expect(button('保存接入配置').disabled).toBe(true);
  for (const text of ['配置接入通道', '查看接入通道', '新增连接', '新增 MQTT 连接']) expect(button(text)).toBeUndefined();
  expect(mqttApi.options).not.toHaveBeenCalled(); expect(mqttApi.list).not.toHaveBeenCalled();
  expect(mqttApi.create).not.toHaveBeenCalled(); expect(mqttApi.setEnabled).not.toHaveBeenCalled();
  expect(deviceApi.onboard).not.toHaveBeenCalled();
});
it.each([
  ['雷达', 'RADAR_TCP_V3_0_0', 'org-radar', 'district-north', '192.0.2.20', 5001],
  ['四通道反制设备', 'COUNTERMEASURE_TCP_4CH_V2_0', 'org-counter', 'district-south', '198.51.100.30', 6002]
])('%s 接入不依赖 MQTT 通道，使用所选范围及自己的 TCP 协议参数', async (type, protocol, org, district, ip, port) => {
  permissions.connections = false;
  mqttApi.options.mockRejectedValue(new Error('MQTT 通道不可用'));
  mqttApi.scopes.mockResolvedValue([{ org_id: org, org_name: '接入单位', district_id: district, district_name: '接入区域' }]);
  await mount(); await click('接入设备'); await click(type);
  expect(dialog().textContent).not.toContain('MQTT 通道不可用');
  await fill('设备编号', `${org}-new`); await fill('设备名称', type);
  await fill('设备地址', ip); await fill('端口', String(port)); await fill('允许网段', `${ip}/32`);
  await choose('所属单位 / 区域', '接入单位 / 接入区域');
  if (type === '四通道反制设备') {
    await fill('控制器地址', '9'); await choose('线缆编码', 'ASCII_HEX_COMPACT');
  } else {
    await fill('雷达识别码引用', 'env:RADAR_TEST_CODE');
    expect([...document.querySelectorAll('.el-select-dropdown__item')].some(el => el.textContent === 'MQTT')).toBe(false);
  }
  await click('保存接入配置');
  expect(deviceApi.onboard).toHaveBeenCalledWith(expect.objectContaining({ protocol_code: protocol, owner_org_id: org,
    district_id: district, host: ip, port, allowed_cidrs: `${ip}/32`, ...(type === '雷达'
      ? { recognition_code_ref: 'env:RADAR_TEST_CODE' } : { device_address: 9, wire_encoding: 'ASCII_HEX_COMPACT' }) }), expect.any(String));
  expect(deviceApi.onboard.mock.calls[0][0]).not.toHaveProperty('broker_id');
  expect(mqttApi.options).not.toHaveBeenCalled(); expect(mqttApi.create).not.toHaveBeenCalled();
});
it('本机模拟雷达由用户手动填写并明确提交模拟来源，切换类型清除该选择', async () => {
  await mount(); await click('接入设备'); await click('雷达');
  const radios = [...dialog().querySelectorAll('.el-radio')];
  expect(radios.find(el => el.textContent === '真实设备').classList.contains('is-checked')).toBe(true);
  radios.find(el => el.textContent === '本机模拟测试').click(); await settle();
  await fill('设备编号', 'manual-test-27'); await fill('设备名称', '手工测试雷达');
  await fill('设备地址', '127.0.0.1'); await fill('端口', '15002'); await fill('允许网段', '127.0.0.1/32');
  await choose('所属单位 / 区域', '单位 / 东区');
  await click('保存接入配置');
  expect(deviceApi.onboard).toHaveBeenCalledWith(expect.objectContaining({ simulated: true, device_no: 'manual-test-27', port: 15002 }), expect.any(String));
  await click('接入设备'); await click('雷达');
  [...dialog().querySelectorAll('.el-radio')].find(el => el.textContent === '本机模拟测试').click(); await settle();
  await click('四通道反制设备'); expect(dialog().textContent).not.toContain('本机模拟测试');
  await click('雷达');
  expect([...dialog().querySelectorAll('.el-radio')].find(el => el.textContent === '真实设备').classList.contains('is-checked')).toBe(true);
});
it.each([false, 'unavailable'])('未开放模拟能力（%s）时保持真实 TCP 接入可用', async state => {
  if (state === false) deviceApi.onboardingOptions.mockResolvedValue({ manual_radar_simulation_allowed: false });
  else deviceApi.onboardingOptions.mockRejectedValue(new Error('服务暂不可用'));
  await mount(); await click('接入设备'); await click('雷达');
  expect(dialog().textContent).not.toContain('本机模拟测试');
  expect(button('保存接入配置').disabled).toBe(false);
});
it('无设备操作权限时也不显示接入配置入口', async () => {
  permissions.operate = false; await mount(); expect(button('接入设备').disabled).toBe(true);
  expect(button('接入配置')).toBeUndefined(); expect(mqttApi.list).not.toHaveBeenCalled();
});
it('天气档案编辑锁定编号、类型及范围，并携带原版本更新', async () => {
  const row = { device_id: 'w1', device_no: 'WX-OLD', name: '旧气象站', device_type_code: 'weather_sensor', version: 4, enabled: false };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row });
  weatherSensorsApi.get.mockResolvedValue({ ...row, owner_org_id: 'org1', district_id: 'd1', model: 'M1' });
  weatherSensorsApi.update.mockResolvedValue({ ...row, version: 5 });
  await mount(); await click('编辑');
  expect([...dialog().querySelectorAll('.access-type')].every(el => el.disabled)).toBe(true);
  expect([...dialog().querySelectorAll('input')].find(el => el.value === 'WX-OLD').disabled).toBe(true);
  await fill('设备名称', '更新气象站'); await click('保存档案');
  expect(weatherSensorsApi.update).toHaveBeenCalledWith('w1', expect.objectContaining({ version: 4, device_no: 'WX-OLD', name: '更新气象站', model: 'M1', owner_org_id: 'org1', district_id: 'd1' }));
  expect(deviceApi.update).not.toHaveBeenCalled();
});
it.each([
  ['LINGYUN_MQTT_V8_6', 'tdoa', 'replay', false],
  ['EO_EDGE_MQTT_20250826', 'eo', 'replay', true],
  ['LINGYUN_MQTT_V8_6', 'radar', 'live', true]
])('%s 已有设备编辑保留原身份、来源 %s 和原通道', async (protocol, type, source, enabled) => {
  const row = { device_id: `existing-${type}`, device_no: `${type}-OLD`, name: '原设备', version: 3 };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row, protocol_code: protocol, model: 'T1' });
  mqttApi.options.mockResolvedValue([{ broker_id: 'original-broker', name: '已有通道', source_mode: source, owner_org_id: 'org1', district_id: 'd1', enabled }]);
  deviceApi.protocolStatus.mockResolvedValue({ details: { broker_id: 'original-broker', source_mode: source, device_type_abbr: type,
    provider_code: 'original-provider', edge_id: 'original-edge', external_device_id: `external-${type}` } });
  deviceApi.update.mockResolvedValue({ device: row });
  await mount(); await click('编辑'); await fill('设备名称', '修改名称');
  expect(dialog().textContent).toContain('沿用已登记通道');
  for (const label of ['外部设备编号', type === 'eo' ? '边缘中心 ID' : '提供方编码']) {
    const item = [...dialog().querySelectorAll('.el-form-item')].find(el => el.querySelector('label')?.textContent === label);
    expect(item.querySelector('input').disabled).toBe(true);
  }
  await click('保存');
  expect(deviceApi.update).toHaveBeenCalledWith(row.device_id, expect.objectContaining({ version: 3, protocol_code: protocol,
    broker_id: 'original-broker', source_mode: source, external_device_id: `external-${type}`, name: '修改名称', model: 'T1',
    ...(type === 'eo' ? { edge_id: 'original-edge' } : { provider_code: 'original-provider', device_type_abbr: type }) }), expect.any(String));
  if (type === 'eo') expect(deviceApi.update.mock.calls[0][1]).toMatchObject({ longitude: null, latitude: null });
  else expectNoLocation(deviceApi.update.mock.calls[0][1]);
  expect(deviceApi.onboard).not.toHaveBeenCalled(); expect(mqttApi.create).not.toHaveBeenCalled(); expect(mqttApi.setEnabled).not.toHaveBeenCalled();
});
it('已有模拟设备通道读取失败时可重试，保留草稿且不能带缺失绑定保存', async () => {
  const row = { device_id: 'sim-edit', device_no: 'SIM-EDIT', name: '模拟设备', version: 2, owner_org_id: 'org1', district_id: 'd1' };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row, protocol_code: 'LINGYUN_MQTT_V8_6' });
  deviceApi.protocolStatus.mockResolvedValue({ details: { broker_id: 'sim-broker', source_mode: 'replay', device_type_abbr: 'tdoa', provider_code: 'provider', external_device_id: 'external' } });
  mqttApi.options.mockRejectedValueOnce(new Error('演示通道读取失败'));
  await mount(); await click('编辑'); await fill('设备名称', '保留草稿');
  expect(dialog().textContent).toContain('演示通道读取失败'); expect(button('保存').disabled).toBe(true);
  mqttApi.options.mockResolvedValue([{ broker_id: 'sim-broker', name: '已恢复通道', source_mode: 'replay', owner_org_id: 'org1', district_id: 'd1', enabled: true }]);
  await click('重新加载接入资料');
  expect(dialog().textContent).toContain('已恢复通道'); expect(button('保存').disabled).toBe(false);
  expect([...dialog().querySelectorAll('input')].some(el => el.value === '保留草稿')).toBe(true);
  expect(deviceApi.update).not.toHaveBeenCalled();
});
it.each([['天气传感器', '保存档案'], ['雷达', '保存接入配置']])('接入范围加载失败时阻止 %s 提交，重试成功后恢复', async (type, save) => {
  mqttApi.scopes.mockRejectedValueOnce(new Error('范围读取失败'));
  await mount(); await click('接入设备'); await click(type);
  expect(dialog().textContent).toContain('范围读取失败'); expect(button(save).disabled).toBe(true);
  await click('重新加载接入资料'); expect(button(save).disabled).toBe(false);
  expect(weatherSensorsApi.create).not.toHaveBeenCalled();
});
function expectNoLocation(body) {
  for (const field of ['longitude', 'latitude', 'coordinate_system']) expect(body).not.toHaveProperty(field);
}
function expectPositionLocked() {
  expect(dialog().textContent).not.toContain('安装经度');
  expect(dialog().textContent).not.toContain('安装纬度');
  expect(button('打开地图选点')).toBeUndefined();
  expect(button('清空坐标')).toBeUndefined();
}
it('雷达自动定位，切换设备类型不带入手填点，连续提交只调用一次', async () => {
  let complete;
  deviceApi.onboard.mockImplementation(() => new Promise(resolve => { complete = resolve; }));
  await mount(); await click('接入设备'); await click('四通道反制设备');
  await fill('安装经度', '118.6592400'); await fill('安装纬度', '37.4300000');
  await click('雷达');
  expectPositionLocked();
  expect(dialog().textContent).toContain('自动定位');
  expect(dialog().textContent).toContain('WGS-84');
  await fill('设备编号', 'RD-2'); await fill('设备名称', '雷达'); await fill('型号', 'R2'); await fill('安装位置', '东门楼顶');
  await fill('设备地址', '192.0.2.20'); await fill('端口', '5001'); await fill('允许网段', '192.0.2.0/24');
  await choose('所属单位 / 区域', '单位 / 东区');
  button('保存接入配置').click(); button('保存接入配置').click(); await settle();
  expect(deviceApi.onboard).toHaveBeenCalledOnce();
  expect(deviceApi.onboard).toHaveBeenCalledWith(expect.objectContaining({ protocol_code: 'RADAR_TCP_V3_0_0', model: 'R2', address: '东门楼顶', host: '192.0.2.20', port: 5001, rtk_enabled: false, owner_org_id: 'org1', district_id: 'd1' }), expect.any(String));
  expectNoLocation(deviceApi.onboard.mock.calls[0][0]);
  complete({ device: { device_id: 'new-1' } }); await settle();
});

it('地图坐标必须成对填写，避免设备落到不完整位置', async () => {
  await mount(); await click('接入设备'); await click('四通道反制设备');
  await fill('设备编号', 'CTR-3'); await fill('设备名称', '设备'); await fill('设备地址', '192.0.2.21');
  await fill('端口', '5001'); await fill('允许网段', '192.0.2.0/24'); await fill('安装经度', '118.6592400');
  await choose('所属单位 / 区域', '单位 / 东区'); await click('保存接入配置');
  expect(deviceApi.onboard).not.toHaveBeenCalled();
  expect(ElMessage.error).toHaveBeenCalledWith('经度和纬度必须同时填写');
  await fill('安装纬度', '37.4300000'); await click('保存接入配置');
  expect(deviceApi.onboard.mock.calls[0][0]).toMatchObject({ longitude: 118.65924, latitude: 37.43, coordinate_system: 'WGS-84' });
});

it.each(['GCJ02', 'BD-09', undefined])('已有 %s 坐标不随资料保存重标 WGS-84，重新录入后才可保存', async coordinateSystem => {
  const row = { device_id: 'coordinate-check', device_no: 'position-check', name: '坐标检查设备', version: 3, owner_org_id: 'org1', district_id: 'd1' };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row, protocol_code: 'COUNTERMEASURE_TCP_4CH_V2_0',
    longitude: 111.72, latitude: 29.31, coordinate_system: coordinateSystem, allowed_cidrs: '192.0.2.0/24',
    connection: { host: '192.0.2.23', port: 5001 } });
  deviceApi.update.mockResolvedValue({ device: row });
  await mount(); await click('编辑');
  expect(dialog().textContent).toContain('无法按 WGS-84 保存');
  await fill('设备名称', '更新资料'); await click('保存');
  expect(deviceApi.update).not.toHaveBeenCalled();
  await click('清空坐标');
  await fill('安装经度', '113.46'); await fill('安装纬度', '30.58'); await click('保存');
  expect(deviceApi.update).toHaveBeenCalledWith(row.device_id,
    expect.objectContaining({ longitude: 113.46, latitude: 30.58, coordinate_system: 'WGS-84', name: '更新资料' }), expect.any(String));
});

it.each([
  ['RADAR_TCP_V3_0_0', 'AUTO', 'WGS-84', true], ['RADAR_TCP_V3_0_0', undefined, 'GCJ-02', false],
  ['COUNTERMEASURE_TCP_4CH_V2_0', 'UNKNOWN', null, false], ['COUNTERMEASURE_TCP_4CH_V2_0', 'AUTO', 'WGS84', true]
])('台账只读位置 %s %s 不随资料覆盖或清空，保留 RTK 开关', async (protocol, position_mode, coordinate_system, rtk_enabled) => {
  const row = { device_id: 'existing', device_no: 'S-1', name: '原名称', version: 3, owner_org_id: 'org1', district_id: 'd1', position_mode };
  deviceApi.list.mockResolvedValue({ items: [row], total: 1, page: 1, size: 10 });
  deviceApi.detail.mockResolvedValue({ device: row, protocol_code: protocol, protocol_configuration: { rtk_enabled },
    longitude: 111.72, latitude: 29.31, coordinate_system, allowed_cidrs: '192.0.2.0/24',
    connection: { host: '192.0.2.23', port: 5001 } });
  deviceApi.update.mockResolvedValue({ device: row });
  await mount(); await click('编辑');
  expectPositionLocked();
  if (coordinate_system?.startsWith('WGS')) expect(dialog().textContent).toContain('111.72');
  else expect(dialog().textContent).not.toContain('111.72');
  await fill('设备名称', '更新资料'); await click('保存');
  const body = deviceApi.update.mock.calls[0][1];
  expect(body).toMatchObject({ name: '更新资料', version: 3, protocol_configuration: { rtk_enabled } });
  expectNoLocation(body);
});
