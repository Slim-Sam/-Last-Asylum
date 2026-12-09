// Real layout regression, separate from jsdom (which has no layout engine).
// npm install --prefix /tmp/helper-browser playwright-core@1.65.2 @sparticuz/chromium@158.0.1
// Start: python3 scripts/preview_helper.py --port 8080
// NODE_PATH=/tmp/helper-browser/node_modules node scripts/tests/helper_browser_test.js
// Optional: LD_LIBRARY_PATH for Chromium's system libraries; HELPER_PREVIEW_URL.
const assert = require('node:assert/strict');
const {chromium: playwright} = require('playwright-core');

(async () => {
  const chromium = (await import(require.resolve('@sparticuz/chromium'))).default;
  const browser = await playwright.launch({
    executablePath: process.env.HELPER_CHROMIUM_PATH || await chromium.executablePath(),
    args: chromium.args.filter(arg => !['--disable-web-security','--allow-running-insecure-content'].includes(arg)),
    headless: true
  });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    const url = process.env.HELPER_PREVIEW_URL || 'http://127.0.0.1:8080/';
    await page.route('**/*', route => new URL(route.request().url()).origin === new URL(url).origin
      ? route.continue() : route.abort());
    async function fits(label) {
      const metrics = await page.evaluate(() => ({
        width: innerWidth,
        documentWidth: document.documentElement.scrollWidth,
        overflow: [...document.querySelectorAll('main *')].filter(n=>n.getBoundingClientRect().right>innerWidth+2).slice(0,8).map(n=>[n.tagName,n.id,n.className,n.textContent.slice(0,70)]),
        tabs: [...document.querySelectorAll('nav button')].map(button => {
          const rect = button.getBoundingClientRect();
          return {left: rect.left, right: rect.right, height: rect.height};
        })
      }));
      assert(metrics.documentWidth <= metrics.width + 1, label + ': horizontal overflow ' + JSON.stringify(metrics));
      assert.deepEqual(metrics.overflow, [], label + ': visible content clipped outside viewport');
      assert.equal(metrics.tabs.length, 4);
      for (const tab of metrics.tabs) {
        assert(tab.left >= 0 && tab.right <= metrics.width + 1 && tab.height >= 44, label + ': clipped/small nav target');
      }
    }
    for (const width of [320,360,454,768]) {
      await page.setViewportSize({width, height:854});
      await page.goto(url);
      assert.match(await page.locator('meta[http-equiv="Content-Security-Policy"]').getAttribute('content'), /connect-src 'none'/);
      assert.match(await page.locator('header h1').textContent(), /Помощник Last Asylum/);
      for (const tab of ['map','settings','scripts','scan']) {
        await page.locator('nav [data-t="'+tab+'"]').click();
        assert.equal(await page.locator('main > section.on').getAttribute('id'), 's-'+tab);
        await fits(width+'/'+tab);
      }
      await page.locator('nav [data-t="map"]').click();
      await page.locator('#s-map details').evaluateAll(nodes => nodes.forEach(node => { node.open = true; }));
      await fits(width+'/expanded-reference');
      // Synthetic browser-only observations: no device, DB writes or real account.
      await page.evaluate(() => {
        window.AndroidHost.getVerifiedHeroes = () => JSON.stringify({ok:true,heroes:[
          {name:'Марлена',rarity:'UR',bm:'12345678',cnn_inspected:true,squad:'1',squad_source:'hero_inspector',squad_updated:'Тестовый длинный статус наблюдения без даты аккаунта',slots:[]},
          {name:'ТестовыйГеройБезПробеловДляПроверкиПереносов',bm:'123456789',cnn_inspected:true,squad:'1',squad_source:'hero_inspector',slots:[]}
        ]});
        window.refreshVerifiedHeroes();
      });
      await fits(width+'/synthetic-heroes');
      console.log('PASS Chromium '+width+': four tabs, expanded reference, synthetic heroes, no overflow');
    }
    assert.deepEqual(errors, [], 'uncaught browser errors');
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
