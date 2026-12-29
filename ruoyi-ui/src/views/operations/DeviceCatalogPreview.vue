<script setup>
import { computed, ref, watch } from 'vue';
import DeviceLocationMap from '@/components/DeviceLocationMap.vue';
import DeviceInformationPanel from '@/components/DeviceInformationPanel.vue';
import WeatherObservationPanel from './WeatherObservationPanel.vue';
import { catalogInformation } from '@/utils/deviceInformationPresentation.js';
import { maintenanceTime as formatTime } from './maintenance/presentation.js';
import { display, formatDeviceNo, statusType } from '@/utils/format.js';
import { catalogChannelText, catalogConnectionText, devicePositionMode, eoSubscriptionText, isLiveVideoOnly, positionModeText } from '@/utils/deviceCatalog.js';
const props = defineProps({ detail: { type: Object, default: null }, loading: Boolean, error: { type: String, default: '' }, observationsAllowed: { type: Boolean, default: true } });
defineEmits(['refresh']);
const tab = ref('location');
const device = computed(() => ({ ...props.detail?.device, ...props.detail }));
const isWeather = computed(() => props.detail?.device?.device_type_code === 'weather_sensor');
const archive = computed(() => catalogInformation(props.detail));
function fieldValue(key) { return key === 'device_no' ? formatDeviceNo(device.value[key]) : display(device.value[key]); }
watch(() => [props.detail?.device?.device_id, props.observationsAllowed], () => { tab.value = isWeather.value && props.observationsAllowed ? 'weather' : 'location'; });
const fields = computed(() => ({
  location: [['longitude', '经度', '°'], ['latitude', '纬度', '°'], ['ground_elevation_m', '地面海拔', 'm'], ['mount_height_m', '架设高度', 'm'], ['altitude_m', '海拔高度', 'm'], ['coordinate_system', '坐标系'], ['address', '安装位置'], ['region_name', '所属区域']],
  basic: [['device_no', '设备编号'], ['device_type_name', '设备类型'], ['model', '设备型号'], ['vendor', '供应商'], ['firmware_version', '固件版本'], ['owner_name', '产权单位']],
  region: [['region_name', '所属区域'], ['owner_name', '产权单位'], ['address', '安装位置'], ['altitude_datum', '高度基准']]
}[tab.value] || []));
</script>

<template>
  <el-card v-loading="loading" class="catalog-preview">
    <template #header><div class="table-toolbar"><b>设备详情预览</b><slot name="actions" /><el-button link type="primary" :disabled="!detail" @click="$emit('refresh')">刷新信息</el-button></div></template>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-empty v-else-if="!detail && !loading" description="请选择设备查看信息" />
    <template v-if="detail">
      <div class="preview-identity"><h2>{{ device.name }}</h2><el-tag :type="statusType(device.connectivity)" effect="plain">{{ isWeather && device.protocol_code==='WEATHER_PENDING' ? '待接入' : catalogConnectionText(device) }}</el-tag></div>
      <p class="muted mono" :title="device.device_no">设备编号：{{ formatDeviceNo(device.device_no) }}</p>
      <p v-if="eoSubscriptionText(device)" class="muted">{{ eoSubscriptionText(device) }}</p>
      <el-tag v-if="!isWeather || device.simulated" size="small" :type="device.simulated || device.source_mode==='replay' ? 'warning' : 'info'" effect="plain">{{ device.simulated ? '模拟数据' : ({live:'真实链路数据', replay:'回放数据'})[device.source_mode] || '来源未登记' }}</el-tag>
      <el-tabs v-model="tab" class="preview-tabs"><el-tab-pane v-if="isWeather && observationsAllowed" label="气象观测" name="weather" /><el-tab-pane label="位置概览" name="location" /><el-tab-pane label="基础参数" name="basic" /><el-tab-pane label="接口信息" name="connection" /><el-tab-pane label="所属区域" name="region" /><el-tab-pane label="完整档案 / 厂家资料" name="archive" /></el-tabs>
      <template v-if="tab==='location'">
        <p class="muted">定位方式：{{ positionModeText(devicePositionMode(device)) }}</p>
        <slot name="location-actions" :device="device" />
        <DeviceLocationMap :device="device" />
      </template>
      <dl v-if="fields.length" class="preview-fields"><template v-for="[key,label,unit] in fields" :key="key"><dt>{{ label }}</dt><dd :title="key === 'device_no' ? device[key] : undefined">{{ fieldValue(key) }}<span v-if="device[key] != null && unit"> {{ unit }}</span></dd></template></dl>
      <template v-if="tab==='connection'">
        <dl class="preview-fields"><dt>接入协议</dt><dd>{{ device.protocol_code==='WEATHER_PENDING' ? '待确认' : display(device.protocol_code) }}</dd><dt>协议版本</dt><dd>{{ display(device.protocol_version) }}</dd><dt>接入通道</dt><dd>{{ display(catalogChannelText(device)) }}</dd><dt>最后心跳</dt><dd>{{ formatTime(device.last_heartbeat_at) }}</dd></dl>
        <p v-if="isLiveVideoOnly(device)" class="muted">仅提供视频及已绑定的只读状态，不提供设备控制。</p>
        <dl v-else-if="detail.connection_visible" class="preview-fields"><dt>传输方式</dt><dd>{{ display(detail.connection?.transport) }}</dd><dt>主机</dt><dd>{{ display(detail.connection?.host) }}</dd><dt>端口</dt><dd>{{ display(detail.connection?.port) }}</dd></dl>
        <p v-else class="muted">连接参数按操作权限提供。</p>
      </template>
      <WeatherObservationPanel v-if="observationsAllowed && tab==='weather' && device.device_id" :device-id="device.device_id" />
      <DeviceInformationPanel v-if="tab==='archive'" purpose="catalog" :information="archive" @refresh="$emit('refresh')" />
    </template>
  </el-card>
</template>

<style scoped>
.catalog-preview { min-width: 0; }
.preview-identity { display: flex; align-items: flex-start; gap: 10px; }
.preview-identity h2 { margin: 0; font-size: 16px; line-height: 1.5; overflow-wrap: anywhere; }
.preview-tabs { margin-top: 12px; }
.preview-fields { display: grid; grid-template-columns: 85px minmax(0, 1fr); gap: 14px 12px; font-size: 13px; line-height: 1.6; }
.preview-fields dt { color: #7a8798; }
.preview-fields dd { margin: 0; overflow-wrap: anywhere; }
.catalog-preview :deep(.el-card__header) { background: #fff; }
</style>
