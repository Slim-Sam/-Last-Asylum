/* Offline OCR experiment on fixed crops, not used by the app. */
'use strict';
const fs = require('fs');
const {createWorker} = require('tesseract.js');
if (require('tesseract.js/package.json').version !== '5.1.1' ||
    require('tesseract.js-core/package.json').version !== '5.1.1') {
  throw new Error('Need tesseract.js/core 5.1.1');
}
(async () => {
  const tests = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const worker = await createWorker('rus', 1, {langPath: process.argv[3], gzip: false, cacheMethod: 'none'});
  let correct = 0, clear = 0;
  try {
    await worker.setParameters({tessedit_pageseg_mode: '6'});
    for (const t of tests) {
      const text = (await worker.recognize(t.path)).data.text.trim();
      const numbers = (text.match(/\d[\d,]*/g) || []).map(v => Number(v.replaceAll(',', '')));
      if (t.blocked) {
        // This is a known, manually marked occlusion, not an occlusion detector.
        console.log(`\n${t.name}: SCREEN OBSTRUCTED (manually labelled), do not accept\n${text}`);
      } else {
        clear++;
        const matched = JSON.stringify(numbers) === JSON.stringify(t.expectedNumbers);
        correct += matched ? 1 : 0;
        console.log(`\n${t.name}: ${matched ? 'number sequence matches' : 'NUMBER MISMATCH'}\n${text}`);
      }
    }
  } finally { await worker.terminate(); }
  console.log(`\nNumbers: ${correct}/${clear} unobstructed examples; row text not automatically graded. ` +
              'Fixed manually chosen crops; known occlusion labelled manually; no Android test.');
  if (correct !== clear) process.exitCode = 1;
})().catch(e => { console.error(e); process.exitCode = 1; });
