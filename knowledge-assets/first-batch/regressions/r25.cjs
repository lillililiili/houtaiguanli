// Vue source, router and product components run in a private browser. HTTP fixtures are local.
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createRequire } = require('node:module');
const { pathToFileURL } = require('node:url');

async function run(front, negative) {
  const fromFront = createRequire(path.join(front, 'package.json'));
  const { chromium, expect } = fromFront('@playwright/test');
  const { createServer } = await import(pathToFileURL(path.join(path.dirname(fromFront.resolve('vite/package.json')), 'dist/node/index.js')));
  const vuePlugin = fromFront('@vitejs/plugin-vue').default;
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), 'r25-'));
  let server, browser;
  const errors = [];
  try {
    let execPath = process.env.REGRESSION_CHROMIUM;
    if (!execPath && !fs.existsSync(chromium.executablePath()) && process.platform === 'win32') {
      execPath = [process.env['ProgramFiles(x86)'], process.env.ProgramFiles].filter(Boolean)
        .map(p => path.join(p, 'Microsoft', 'Edge', 'Application', 'msedge.exe')).find(p => fs.existsSync(p));
    }
    browser = await chromium.launch({headless:true, ...(execPath ? {executablePath:execPath} : {})});
    const shell = fs.readFileSync(path.join(__dirname, 'r25-entry.mjs'), 'utf8');
    const fixtures = [
      {id:'sample-b', no:'QA-FILE-B', filename:'审核副本 B.txt'},
      {id:'sample-a', no:'QA-FILE-A', filename:'审核副本 A.txt'}
    ];
    const entry = '/__r25_entry.js';
    const harness = {
      name:'r25-local-harness',
      resolveId(id) { if (id === entry) return path.join(front,'__r25_entry.js'); },
      load(id) { if (id === path.join(front,'__r25_entry.js').replaceAll('\\','/') || id === path.join(front,'__r25_entry.js')) return shell; },
      configureServer(vite) {
        vite.middlewares.use((req,res,next) => {
          if (req.url.split('?')[0] !== '/__r25') return next();
          res.setHeader('Content-Type','text/html;charset=utf-8');
          res.end('<!DOCTYPE html><html lang="zh"><meta charset="utf-8"><div id="app"></div>'+
            '<script src="/assets/js/vendor/echarts.min.js"></script><script src="/assets/js/ui.js"></script>'+
            '<script src="/assets/js/charts.js"></script><script type="module" src="'+entry+'"></script></html>');
        });
      }
    };
    server = await createServer({configFile:false, envFile:false, root:front, cacheDir:temporary, logLevel:'error',
      plugins:[harness,vuePlugin()],resolve:{alias:{'@':path.join(front,'src')}},
      optimizeDeps:{entries:[],include:['vue','pinia','vue-router','naive-ui','@vicons/ionicons5','hls.js']},
      server:{host:'127.0.0.1',port:0,hmr:false,watch:null}});
    await server.listen();
    const port = server.httpServer.address().port;
    const origin = 'http://127.0.0.1:'+port;
    const page = await browser.newPage({viewport:{width:1440,height:900}});
    page.on('pageerror', err=>errors.push(err.message));
    const listed = [];
    await page.route('**/*', async route=>{
      const url = new URL(route.request().url());
      if (url.origin !== origin) return route.abort();
      if (!url.pathname.startsWith('/api/')) return route.continue();
      const api = url.pathname.replace(/^\/api\/v1/,'');
      const reply = data=>route.fulfill({json:{ok:true,data}});
      if (api === '/auth/me') return reply({account_id:'training-user',account:'training',menu_keys:['evidence'],permission_codes:['evidence:read']});
      if (api === '/evidence-ledger/stats') return reply({total:2,by_kind:[],by_status:[],by_custody:[]});
      if (api === '/evidence-ledger') {
        const keyword=url.searchParams.get('q');
        listed.push(keyword);
        const rows=fixtures.filter(f=>!keyword || f.id===keyword).map(f=>({
          source_kind:'FILE',source_id:f.id,evidence_no:f.no,category:'IMAGE',original_name:f.filename,
          occurred_at:1700000000000,size_bytes:40,status:'PENDING',source_mode:'mock'
        }));
        return reply({items:rows,total:rows.length,page:1,size:10});
      }
      const match=/^\/evidence-files\/(sample-[ab])$/.exec(api);
      if (match) {
        const f=fixtures.find(f=>f.id===(negative && match[1]==='sample-a' ? 'sample-b' : match[1]));
        return reply({evidence_id:f.id,evidence_no:f.no,original_name:f.filename,source_device_name:'档案测试来源 '+f.no,status:'PENDING',links:[],holds:[],
          kind_code:'IMAGE',mime_type:'text/plain',source_mode:'mock',size_bytes:40,captured_at:1700000000000});
      }
      if (api === '/realtime/events') return route.fulfill({contentType:'text/event-stream',body:': fixture\n\n'});
      return route.fulfill({status:404,json:{ok:false,error:{code:'NOT_FOUND',message:'测试夹具未提供该读取'}}});
    });
    const where = '/__r25';
    async function assertLocated(f) {
      await expect(page).toHaveURL(new RegExp('#/evidence[?]file='+f.id+'$'));
      await expect(page.locator('.evidence-list tbody tr.on button')).toHaveText(f.no,{timeout:6000});
      await expect(page.locator('.evidence-list tbody tr.on')).toContainText(f.filename);
      await expect(page.locator('.evidence-detail')).toContainText('档案测试来源 '+f.no,{timeout:6000});
    }
    await page.goto(origin+where+'#/evidence');
    await expect(page.locator('.evidence-list tbody tr')).toHaveCount(2,{timeout:50000});
    const filter=page.getByPlaceholder('编号 / 名称');
    await filter.fill('sample-b');
    await expect(page.locator('.evidence-list tbody tr')).toHaveCount(1);
    await page.evaluate(()=>{ location.hash='/gallery'; });
    await page.getByRole('link',{name:'查看证据详情'}).click();
    await assertLocated(fixtures[1]);
    await page.reload();
    await assertLocated(fixtures[1]);
    await page.evaluate(()=>{ location.hash='/gallery'; });
    await page.getByRole('button',{name:'下一份'}).click();
    await page.getByRole('link',{name:'查看证据详情'}).click();
    await assertLocated(fixtures[0]);
    await page.getByRole('button',{name:'返回全部证据'}).click();
    await expect(page).toHaveURL(/#\/evidence$/);
    await expect(page.locator('.evidence-list tbody tr')).toHaveCount(2);
    await expect(filter).toHaveValue('');
    if (!listed.includes('sample-a') || !listed.includes('sample-b') || listed.at(-1)!==null) {
      throw new Error('缺少实际台账请求的定位或清除筛选证据');
    }
    if (errors.length) throw new Error('浏览器脚本报错：'+errors.join('；'));
    return {status:'passed',evidence:'Chromium 实际点击两条记录、读回高亮行与不同文件名、刷新保持 A、返回全部后两行。',detail:'真实 Vue 预览组件与台账页、哈希路由、隔离只读 HTTP 夹具；已核对台账请求 q 参数及清空，不涉及正式后台或文件。'};
  } catch (e) {
    const message = String(e.message || e);
    const unavailable=/Executable doesn't exist|spawn EPERM|spawn EACCES|browserType.launch|listen EACCES|EADDRINUSE|esbuild.*platform|could not locate|Cannot find module/i.test(message);
    return {status:unavailable?'blocked':'failed',evidence:unavailable?'浏览器环境未就绪。':'浏览器断言或运行失败。',detail:(errors.slice(0,2).join('；')+' '+message).replace(/\x1b\[[0-9;]*m/g,'').trim().slice(0,1050)};
  } finally {
    if (browser) await browser.close();
    if (server) await server.close();
    fs.rmSync(temporary,{recursive:true,force:true});
  }
}
run(path.resolve(process.argv[2]),process.argv.includes('--negative-control'))
  .then(result=>{console.log(JSON.stringify(result));process.exitCode=result.status==='passed'?0:1;})
  .catch(error=>{console.log(JSON.stringify({status:'blocked',evidence:'无法加载本项目的 JS 测试依赖。',detail:error.message}));process.exitCode=2;});
