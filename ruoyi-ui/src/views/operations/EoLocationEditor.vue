<script setup>
import { computed, onBeforeUnmount, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import DeviceCoordinatePicker from '@/components/DeviceCoordinatePicker.vue';
import { deviceApi } from '@/api/devices.js';
import { isUncertainOutcome } from '@/services/apiClient.js';

const props = defineProps({ row: { type: Object, required: true }, disabled: Boolean });
const emit = defineEmits(['refresh']);
const visible = ref(false);
const picking = ref(false);
const saving = ref(false);
const draft = reactive({ id: '', version: null, longitude: '', latitude: '' });
const hasPosition = computed(() => props.row.longitude != null || props.row.latitude != null);
const hasVersion = computed(() => props.row.device_id && Number.isSafeInteger(props.row.version) && props.row.version >= 0);
const stale = computed(() => props.row.device_id !== draft.id || props.row.version !== draft.version);
const blocked = computed(() => !visible.value || !hasVersion.value || props.disabled || stale.value || saving.value);
const isWgs84 = value => ['WGS84', 'WGS-84'].includes(String(value || '').trim().toUpperCase());
const unsupported = computed(() => hasPosition.value && !isWgs84(props.row.coordinate_system));
onBeforeUnmount(() => { visible.value = false; });

function open() {
  if (!hasVersion.value || props.disabled || saving.value) return;
  draft.id = props.row.device_id;
  draft.version = props.row.version;
  for (const field of ['longitude', 'latitude']) {
    const value = props.row[field];
    draft[field] = unsupported.value || value == null ? '' : (typeof value === 'number' && String(value).includes('e') ? value.toFixed(7) : String(value));
  }
  picking.value = false;
  visible.value = true;
}

// 文本框保留用户输入，避免数字控件在失焦时将越界值自动截到边界。
function decimal(value, limit) {
  const text = value.trim();
  return /^[+-]?\d+(?:\.\d{1,7})?$/.test(text) && Math.abs(Number(text)) <= limit ? Number(text) : null;
}
const longitude = computed(() => decimal(draft.longitude, 180));
const latitude = computed(() => decimal(draft.latitude, 90));
const valid = computed(() => longitude.value !== null && latitude.value !== null);
const unchanged = computed(() => !unsupported.value && props.row.longitude != null && props.row.latitude != null
  && longitude.value === Number(props.row.longitude) && latitude.value === Number(props.row.latitude));

async function clearPosition() {
  if (blocked.value || !hasPosition.value) return;
  try {
    await ElMessageBox.confirm('清除后，地图将不再显示这台光电设备的安装点。视频和状态绑定保持不变。', '清除安装坐标',
      { type: 'warning', confirmButtonText: '确认清除', cancelButtonText: '取消' });
  } catch { return; }
  await submit(true);
}

function confirmed(result, id, body) {
  const device = result?.device;
  if (device?.device_id !== id || device.version !== body.version + 1) return false;
  // 详情和设备摘要都可能携带坐标，清除成功时服务端可省略空字段。
  const records = [result, device];
  if (body.clear) return records.every(row => row.longitude == null && row.latitude == null);
  const positions = records.filter(row => 'longitude' in row || 'latitude' in row);
  return positions.length > 0 && positions.every(row => row.longitude === body.longitude
    && row.latitude === body.latitude && isWgs84(row.coordinate_system));
}

async function submit(clear = false) {
  if (blocked.value || (clear ? !hasPosition.value : !valid.value || unchanged.value)) return;
  const { id, version } = draft;
  const body = clear ? { version, clear: true, longitude: null, latitude: null }
    : { version, longitude: longitude.value, latitude: latitude.value, coordinate_system: 'WGS-84' };
  const uncertain = '保存结果未确认，请核对刷新后的设备坐标。';
  saving.value = true;
  try {
    const result = await deviceApi.updateLiveVideoLocation(id, body);
    if (!confirmed(result, id, body)) ElMessage.error(uncertain);
    else ElMessage.success(clear ? '安装坐标已清除' : '安装坐标已保存');
  } catch (error) {
    if (error?.code === 'VERSION_CONFLICT') ElMessage.error('设备资料已变化，请核对后重新填写。');
    else if (isUncertainOutcome(error) || !error?.status || error.status >= 500) ElMessage.error(uncertain);
    else if (error.status === 403) ElMessage.error('当前账号没有修改安装坐标的权限。');
    else {
      ElMessage.error('安装坐标未保存，请核对设备和 WGS-84 经纬度。');
      return;
    }
  } finally {
    saving.value = false;
  }
  visible.value = false;
  emit('refresh', id);
}
</script>

<template>
  <div class="eo-location-actions">
    <span>{{ hasVersion ? '光电安装位置' : '版本缺失，请刷新设备详情' }}</span>
    <el-button size="small" type="primary" plain :disabled="!hasVersion || disabled || saving" @click="open">
      {{ hasPosition ? '修改安装坐标' : '录入安装坐标' }}
    </el-button>
  </div>
  <el-dialog v-model="visible" title="光电安装坐标" class="eo-location-dialog" width="min(660px, 94vw)"
    append-to-body destroy-on-close :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
    <strong>{{ row.name }} · {{ row.device_no }}</strong>
    <p>请填写已核实的 WGS-84 经纬度，最多 7 位小数。只更新安装点，不影响视频和状态绑定。</p>
    <el-alert v-if="stale" title="设备资料已变化，请关闭后重新核对。" type="warning" :closable="false" />
    <el-alert v-else-if="unsupported" title="原坐标系不明确或非 WGS-84，未自动填入。请重新测量或在地图上选点。" type="warning" :closable="false" />
    <el-form class="eo-location-fields" label-position="top" :disabled="blocked" @submit.prevent>
      <el-form-item label="安装经度" required :error="draft.longitude && longitude === null ? '请填写 -180 到 180 之间的十进制度数' : ''">
        <el-input v-model="draft.longitude" autocomplete="off" placeholder="-180 至 180" />
      </el-form-item>
      <el-form-item label="安装纬度" required :error="draft.latitude && latitude === null ? '请填写 -90 到 90 之间的十进制度数' : ''">
        <el-input v-model="draft.latitude" autocomplete="off" placeholder="-90 至 90" />
      </el-form-item>
    </el-form>
    <div class="eo-location-actions">
      <el-button type="primary" link :disabled="blocked" @click="picking = !picking">{{ picking ? '收起地图' : '打开地图选点' }}</el-button>
      <el-button v-if="hasPosition" type="danger" link :disabled="blocked" @click="clearPosition">清除已存坐标</el-button>
    </div>
    <DeviceCoordinatePicker v-if="picking" :longitude="longitude" :latitude="latitude" :disabled="blocked"
      @update:longitude="draft.longitude = $event.toFixed(7)" @update:latitude="draft.latitude = $event.toFixed(7)" />
    <template #footer>
      <el-button :disabled="saving" @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="blocked || !valid || unchanged" @click="submit()">保存坐标</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.eo-location-actions { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 10px; font-size: 13px; }
.eo-location-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 16px; margin-top: 10px; }
@media (max-width: 560px) { .eo-location-fields { grid-template-columns: 1fr; } }
</style>
