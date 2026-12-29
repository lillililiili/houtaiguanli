import { createApp, h } from 'vue';
import { createRouter, createWebHashHistory, RouterView } from 'vue-router';
import { createPinia } from 'pinia';
import PreviewModal from '/src/components/evidence/EvidencePreviewModal.vue';
import EvidencePage from '/src/pages/EvidencePage.vue';
import { loadCurrentUser } from '/src/services/auth.js';
import '/src/assets/css/index.css';

await loadCurrentUser();
const files = ['sample-a', 'sample-b'].map(evidence_id => ({evidence_id}));
const Gallery = {render() { return h(PreviewModal, {evidenceId:'sample-a', files, onReturn:()=>{}}); }};
const router = createRouter({history:createWebHashHistory(), routes:[
  {path:'/', redirect:'/gallery'}, {path:'/gallery', component:Gallery}, {path:'/evidence', component:EvidencePage}
]});
createApp({render:()=>h(RouterView)}).use(createPinia()).use(router).mount('#app');
