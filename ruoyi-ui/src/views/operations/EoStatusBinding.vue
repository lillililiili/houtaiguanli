<script setup>
import { computed, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { deviceApi } from '@/api/devices.js';
import { isUncertainOutcome } from '@/services/apiClient.js';

const props = defineProps({ row: { type: Object, required: true }, disabled: Boolean });
const emit = defineEmits(['refresh']);
const fields = [
  { key: 'broker_id', label: '平台消息服务编号', limit: 36 },
  { key: 'edge_id', label: '边端编号', limit: 64 },
  { key: 'external_device_id', label: '设备上报编号', limit: 32 }
];
const visible = ref(false);
const saving = ref(false);
const draft = reactive({ id: '', version: null, bound: false });
const ids = reactive({});
const available = computed(() => typeof props.row.eo_status_bound === 'boolean' && props.row.device_id
  && Number.isSafeInteger(props.row.version) && props.row.version >= 0);
const canChange = computed(() => available.value && !props.disabled && (props.row.eo_status_bound || props.row.enabled === true));
const stale = computed(() => draft.id !== props.row.device_id || draft.version !== props.row.version
  || draft.bound === props.row.eo_status_bound);
function validId(value, limit) {
  return value.length <= limit && /^[A-Za-z0-9][A-Za-z0-9_.-]*$/.test(value) && !value.includes('..')
    && !/^\d+(?:\.\d+){3}$/.test(value);
}
const invalid = computed(() => draft.bound && fields.find(({ key, limit }) => !validId(ids[key] || '', limit)));
function clearIds() {
  for (const { key } of fields) ids[key] = '';
}
function open() {
  if (!canChange.value || saving.value) return;
  clearIds();
  Object.assign(draft, { id: props.row.device_id, version: props.row.version, bound: !props.row.eo_status_bound });
  visible.value = true;
}
const failureMessages = {
  VIDEO_STATUS_BINDING_CONFLICT: '状态绑定冲突，请核对设备和上报编号。',
  VIDEO_STATUS_BROKER_UNAVAILABLE: '消息服务不可用，请核对服务编号、启用状态和所属单位。',
  VIDEO_STATUS_DEVICE_UNAVAILABLE: '设备当前不可绑定，请核对设备资料和启用状态。',
  VALIDATION_ERROR: '请核对三项编号和设备版本。',
  VERSION_CONFLICT: '设备资料已更新，请核对最新状态。'
};
async function submit() {
  if (!visible.value || saving.value || !canChange.value || stale.value || invalid.value) return;
  const { id, version, bound } = draft;
  const payload = { version, bound };
  if (bound) for (const { key } of fields) payload[key] = ids[key];
  saving.value = true;
  const uncertain = '操作结果未确认，请核对刷新后的绑定状态，避免重复提交。';
  try {
    const result = await deviceApi.bindLiveVideoStatus(id, payload);
    if (result?.device?.device_id !== id || result.device.eo_status_bound !== bound) ElMessage.error(uncertain);
    else ElMessage.success(bound ? '只读状态已绑定，请查看订阅和心跳。' : '已解除状态绑定，视频配置保持不变。');
  } catch (error) {
    const message = failureMessages[error?.code];
    const needsRefresh = isUncertainOutcome(error) || !error?.status || error.status >= 500 || error.code === 'VERSION_CONFLICT';
    ElMessage.error(message || (needsRefresh ? uncertain : '操作未成功，请核对权限和绑定信息。'));
    if (!needsRefresh && message) return;
  } finally {
    saving.value = false;
  }
  visible.value = false;
  emit('refresh', id);
}
</script>

<template>
  <el-button v-if="available" link type="primary" :disabled="!canChange || saving"
    :title="!row.enabled && !row.eo_status_bound ? '设备启用后才能绑定状态' : ''" @click="open">
    {{ row.eo_status_bound ? '解除状态绑定' : '绑定只读状态' }}
  </el-button>
  <el-dialog v-model="visible" class="eo-status-binding" :title="draft.bound ? '绑定协议 C 只读状态' : '解除协议 C 状态绑定'"
    width="min(480px, 92vw)" append-to-body destroy-on-close :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving" @closed="clearIds">
    <strong>{{ row.name }} · {{ row.device_no }}</strong>
    <p>只接收心跳和镜头朝向，不控制设备，不更改视频配置。镜头朝向仍需校准。</p>
    <el-alert v-if="stale" type="warning" :closable="false" title="设备资料已变化，请关闭后重新核对。" />
    <template v-else-if="draft.bound">
      <p>只填已确认的编号，请勿输入地址、账号或密码。</p>
      <el-form label-position="top" :disabled="saving" @submit.prevent>
        <el-form-item v-for="field in fields" :key="field.key" :label="field.label" required
          :error="ids[field.key] && !validId(ids[field.key], field.limit) ? '请检查编号格式和长度' : ''">
          <el-input v-model="ids[field.key]" autocomplete="off" :placeholder="`最多 ${field.limit} 位，字母或数字开头`" />
        </el-form-item>
      </el-form>
      <small>仅限英文字母、数字、下划线、短横线和点，点不能连续。</small>
    </template>
    <p v-else>解除后，平台将停止接收该设备的心跳和镜头朝向。</p>
    <template #footer>
      <el-button :disabled="saving" @click="visible = false">取消</el-button>
      <el-button :type="draft.bound ? 'primary' : 'danger'" :loading="saving" :disabled="!canChange || stale || Boolean(invalid)" @click="submit">
        {{ draft.bound ? '确认绑定' : '确认解除' }}
      </el-button>
    </template>
  </el-dialog>
</template>
