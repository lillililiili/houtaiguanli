import { expect, it, vi } from 'vitest';
import { deviceApi } from '@/api/devices.js';
import { mutation } from '@/services/apiClient.js';

vi.mock('@/services/apiClient.js', () => ({
  mutation: vi.fn(), newIdempotencyKey: prefix => `${prefix}-key`, queryString: vi.fn(), request: vi.fn()
}));

it('协议 C 只读状态走独立的幂等 PUT 接口', () => {
  const body = { version: 0, bound: false };
  deviceApi.bindLiveVideoStatus('eo/1', body);
  expect(mutation).toHaveBeenCalledWith('put', '/v1/live-video-devices/eo%2F1/status-binding', body,
    { idempotencyKey: 'video-status-binding-key' });
});

it('光电安装位置使用独立的幂等 PUT 接口', () => {
  const body = { version: 7, longitude: 110, latitude: 34, coordinate_system: 'WGS-84' };
  deviceApi.updateLiveVideoLocation('eo/1', body);
  expect(mutation).toHaveBeenCalledWith('put', '/v1/live-video-devices/eo%2F1/location', body,
    { idempotencyKey: 'video-device-location-key' });
});
