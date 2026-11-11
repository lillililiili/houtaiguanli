import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { createApp, nextTick } from 'vue';
import ElementPlus, { ElMessage } from 'element-plus';
import MapRegionsDialog from '@/views/operations/MapRegionsDialog.vue';
import { mapApi } from '@/api/maps.js';

vi.mock('@/api/maps.js', () => ({ mapApi: { regions: vi.fn(), previewRegions: vi.fn(), saveRegions: vi.fn() } }));
vi.mock('element-plus', async original => ({ ...await original(), ElMessage: { success: vi.fn() } }));
let app, host;
const initial = { state: 'MISSING', config_version: 0, expected_package_version: 2, district_count: 0, covered_count: 0, districts: [] };
const ready = { ...initial, state: 'READY', district_count: 1, covered_count: 1, sha256: 'checked-content', districts: [{ name: '历下区', district_code: '370102', coverage: 'PARTIAL' }] };
const data = { type: 'FeatureCollection', source: 'OSM', source_url: 'https://www.openstreetmap.org/copyright', data_version: '2026-11-04', features: [] };
const button = text => [...document.querySelectorAll('button')].find(el => el.textContent.trim() === text);
async function settle() { for (let i = 0; i < 20; i++) { await Promise.resolve(); await nextTick(); } }
async function mount() {
  host = document.createElement('div'); document.body.append(host);
  app = createApp(MapRegionsDialog, { modelValue: true, mapPackage: { package_id: 'jinan', city_code: '370100', city_name: '济南市', package_name: '城区地图' } });
  app.use(ElementPlus); app.mount(host); await settle();
}
async function choose() {
  const input = document.querySelector('input[type=file]');
  const file = new File(['{}'], 'regions.geojson', { type: 'application/geo+json' });
  file.text = () => Promise.resolve(JSON.stringify(data));
  Object.defineProperty(input, 'files', { configurable: true, value: [file] });
  input.dispatchEvent(new Event('change')); await settle();
}
beforeEach(() => {
  vi.clearAllMocks(); mapApi.regions.mockResolvedValue(initial); mapApi.previewRegions.mockResolvedValue(ready); mapApi.saveRegions.mockResolvedValue({ ...ready, config_version: 1 });
});
afterEach(async () => { app?.unmount(); await new Promise(resolve => setTimeout(resolve, 250)); host?.remove(); document.body.innerHTML = ''; });

it('缺少区划明确显示缺失，未通过预览不能保存', async () => {
  await mount(); expect(document.body.textContent).toContain('当前地图未配置区县资料');
  expect(button('保存区县资料').disabled).toBe(true);
  await choose(); expect(button('校验并预览').disabled).toBe(false); expect(button('保存区县资料').disabled).toBe(true);
});
it('保存绑定已校验内容和区划/地图版本，保存后回读配置', async () => {
  await mount(); await choose(); button('校验并预览').click(); await settle();
  expect(document.body.textContent).toContain('历下区'); expect(document.body.textContent).toContain('部分覆盖');
  button('保存区县资料').click(); await settle();
  expect(mapApi.saveRegions).toHaveBeenCalledWith('jinan', expect.objectContaining({ expected_version: 0, expected_package_version: 2, preview_sha256: 'checked-content', geojson: data }));
  expect(mapApi.regions).toHaveBeenCalledTimes(2); expect(ElMessage.success).toHaveBeenCalledTimes(1);
});
it('预览后修改来源使预览失效，禁止保存未校验内容', async () => {
  await mount(); await choose(); button('校验并预览').click(); await settle();
  const input = document.querySelector('input[placeholder="例如 OpenStreetMap contributors（ODbL）"]');
  input.value = '其他来源'; input.dispatchEvent(new Event('input')); await settle();
  expect(button('保存区县资料').disabled).toBe(true); expect(mapApi.saveRegions).not.toHaveBeenCalled();
});
it('保存后回读失败不显示成功，不伪造配置已确认', async () => {
  await mount(); await choose(); button('校验并预览').click(); await settle();
  mapApi.regions.mockRejectedValue(new Error('读取失败，请刷新核对'));
  button('保存区县资料').click(); await settle();
  expect(ElMessage.success).not.toHaveBeenCalled(); expect(document.body.textContent).toContain('读取失败，请刷新核对');
});
