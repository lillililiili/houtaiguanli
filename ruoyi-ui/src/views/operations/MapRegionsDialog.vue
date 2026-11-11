<script setup>
import { computed, reactive, ref, shallowRef, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { UploadFilled } from '@element-plus/icons-vue';
import { mapApi } from '@/api/maps.js';

const props = defineProps({ modelValue: Boolean, mapPackage: { type: Object, default: null } });
const emit = defineEmits(['update:modelValue', 'saved']);
const loading = ref(false), saving = ref(false), checking = ref(false), error = ref('');
const current = ref(null), preview = ref(null), files = ref([]);
const geojson = shallowRef(null);
const form = reactive({ source: '', source_url: '', data_version: '' });
let readSequence = 0, fileSequence = 0;
const busy = computed(() => loading.value || saving.value || checking.value);
const shown = computed(() => preview.value || current.value);
const coverageLabel = value => ({ FULL: '完整覆盖', PARTIAL: '部分覆盖', OUTSIDE: '未覆盖' })[value] || '待校验';
const canPreview = computed(() => geojson.value && form.source.trim() && form.source_url.trim() && form.data_version.trim());
const payload = () => ({ geojson: geojson.value, source: form.source.trim(), source_url: form.source_url.trim(), data_version: form.data_version.trim() });
function close() { if (!busy.value) emit('update:modelValue', false); }
function invalidate() { preview.value = null; error.value = ''; }

watch(() => [props.modelValue, props.mapPackage?.package_id], async () => {
  const sequence = ++readSequence;
  if (!props.modelValue || !props.mapPackage) return;
  current.value = null; preview.value = null; files.value = []; geojson.value = null; error.value = '';
  Object.assign(form, { source: '', source_url: '', data_version: '' });
  loading.value = true;
  try {
    const result = await mapApi.regions(props.mapPackage.package_id);
    if (sequence !== readSequence) return;
    current.value = result;
    Object.assign(form, { source: result.source || '', source_url: result.source_url || '', data_version: result.data_version || '' });
  } catch (e) { if (sequence === readSequence) error.value = e.message || '区县配置读取失败，请关闭后重试。'; }
  finally { if (sequence === readSequence) loading.value = false; }
}, { immediate: true });
watch(form, invalidate);

async function chooseFile(file) {
  const selection = ++fileSequence;
  invalidate(); geojson.value = null;
  const raw = file.raw;
  if (!raw || !/\.(geojson|json)$/i.test(raw.name) || raw.size > 10 * 1024 * 1024) {
    files.value = []; error.value = '请选择不超过 10 MiB 的 GeoJSON 或 JSON 文件。'; return;
  }
  const sequence = readSequence;
  try {
    const data = JSON.parse(await raw.text());
    if (sequence !== readSequence || selection !== fileSequence) return;
    if (data?.type !== 'FeatureCollection' || !Array.isArray(data.features)) throw new Error('文件必须是 GeoJSON FeatureCollection。');
    geojson.value = data;
    Object.assign(form, { source: data.source || form.source, source_url: data.source_url || form.source_url, data_version: data.data_version || form.data_version });
  } catch (e) { if (sequence === readSequence && selection === fileSequence) { error.value = e.message || '文件无法读取，请检查 JSON 格式。'; files.value = []; } }
}
function removeFile() { ++fileSequence; geojson.value = null; invalidate(); }
async function check() {
  if (!canPreview.value || !current.value) return;
  checking.value = true; error.value = ''; preview.value = null;
  try { preview.value = await mapApi.previewRegions(props.mapPackage.package_id, payload()); }
  catch (e) { error.value = e.message || '区划校验失败，请检查文件和城市归属。'; }
  finally { checking.value = false; }
}
async function save() {
  if (!preview.value || !current.value) return;
  saving.value = true; error.value = '';
  try {
    await mapApi.saveRegions(props.mapPackage.package_id, {
      ...payload(), expected_version: current.value.config_version,
      expected_package_version: current.value.expected_package_version,
      preview_sha256: preview.value.sha256
    });
    current.value = await mapApi.regions(props.mapPackage.package_id);
    emit('saved', current.value);
    ElMessage.success('区县资料已保存。该地图启用时，前台按此资料开放区县筛选。');
    emit('update:modelValue', false);
  } catch (e) { error.value = e.message || '保存结果未确认，请关闭窗口刷新核对后再操作。'; }
  finally { saving.value = false; }
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="配置区县资料" width="820px" :show-close="!busy" :close-on-click-modal="!busy" :close-on-press-escape="!busy" @update:model-value="close">
    <div v-loading="loading" class="regions-form">
      <div class="regions-heading"><b>{{ mapPackage?.city_name }} · {{ mapPackage?.package_name }}</b><span>城市编码 {{ mapPackage?.city_code }}</span></div>
      <el-alert v-if="current?.state === 'MISSING'" type="warning" :closable="false" show-icon title="当前地图未配置区县资料" description="前台区县下拉暂不可用。导入真实区划边界并通过校验后，保存配置即可开放。" />
      <el-alert v-else-if="current" type="success" :closable="false" show-icon :title="`已配置 ${current.district_count} 个区县 · 配置版本 ${current.config_version}`" :description="`资料版本 ${current.data_version}；覆盖 ${current.covered_count} 个区县。新资料保存为新版本，原资料保留。`" />
      <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" />
      <el-form label-position="top" :disabled="busy || !current">
        <el-form-item label="行政区划文件" required>
          <el-upload v-model:file-list="files" drag accept=".geojson,.json,application/geo+json,application/json" :auto-upload="false" :limit="1" :on-change="chooseFile" :on-remove="removeFile" :disabled="busy || !current">
            <el-icon class="el-icon--upload"><UploadFilled /></el-icon><div>拖拽 GeoJSON 文件，或 <em>点击选择区划文件</em></div>
            <template #tip><div class="el-upload__tip">WGS-84 边界，最大 10 MiB。每个要素需包含 district_code、name、city_code；支持 Polygon / MultiPolygon。区划文件不能用地图裁剪框代替。</div></template>
          </el-upload>
        </el-form-item>
        <div class="form-grid">
          <el-form-item label="资料来源" required><el-input v-model="form.source" placeholder="例如 OpenStreetMap contributors（ODbL）" maxlength="500" /></el-form-item>
          <el-form-item label="资料版本" required><el-input v-model="form.data_version" placeholder="例如 2026-11-04" maxlength="100" /></el-form-item>
          <el-form-item class="wide" label="来源地址" required><el-input v-model="form.source_url" placeholder="https://…" maxlength="1000" /></el-form-item>
        </div>
      </el-form>
      <section v-if="shown" class="regions-preview" aria-label="区县覆盖预览">
        <div class="regions-preview-title"><b>{{ preview ? '待保存资料 · 校验通过' : '当前配置' }}</b><span>{{ shown.district_count || 0 }} 个区县，地图覆盖 {{ shown.covered_count || 0 }} 个</span></div>
        <el-table :data="shown.districts || []" max-height="250" empty-text="尚未配置区县资料">
          <el-table-column prop="district_code" label="行政区划代码" width="150" /><el-table-column prop="name" label="区县名称" />
          <el-table-column label="当前地图覆盖" width="150"><template #default="{ row }"><el-tag :type="row.coverage === 'FULL' ? 'success' : row.coverage === 'PARTIAL' ? 'warning' : 'info'">{{ coverageLabel(row.coverage) }}</el-tag></template></el-table-column>
        </el-table>
      </section>
      <p class="regions-note">区县资料用于地图导航和空间筛选；保存资料不改变业务数据归属或账号权限。未启用地图的配置不会切换前台。</p>
    </div>
    <template #footer><el-button :disabled="busy" @click="close">取消</el-button><el-button :loading="checking" :disabled="busy || !canPreview || !current" @click="check">校验并预览</el-button><el-button type="primary" :loading="saving" :disabled="busy || !preview" @click="save">保存区县资料</el-button></template>
  </el-dialog>
</template>

<style scoped>
.regions-form{display:grid;gap:16px}.regions-heading,.regions-preview-title{display:flex;justify-content:space-between;gap:12px;align-items:center}.regions-heading span,.regions-preview-title span,.regions-note{color:var(--admin-muted);font-size:12px}.regions-form :deep(.el-upload),.regions-form :deep(.el-upload-dragger),.regions-form :deep(.el-upload--text){width:100%}.regions-form :deep(.el-upload-dragger){padding:18px}.regions-form :deep(.el-icon--upload){margin-bottom:6px;font-size:36px}.regions-preview-title{margin-bottom:10px}.regions-note{margin:0;line-height:1.6}
@media(max-width:650px){.regions-heading,.regions-preview-title{align-items:flex-start;flex-direction:column}}
</style>
