/* Исследовательская проверка, не используется приложением и не управляет игрой. */
'use strict';
const fs = require('fs');
const {createWorker} = require('tesseract.js');
if (require('tesseract.js/package.json').version !== '5.1.1' ||
    require('tesseract.js-core/package.json').version !== '5.1.1') {
  throw new Error('Нужны закреплённые версии tesseract.js/core 5.1.1');
}
(async () => {
  const tests = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const worker = await createWorker('rus', 1, {
    langPath: process.argv[3], gzip: false, cacheMethod: 'none'
  });
  let matches = 0, fallback = 0;
  try {
    for (const [index, test] of tests.entries()) {
      await worker.setParameters({tessedit_pageseg_mode: '7'});
      let result = (await worker.recognize(test.path)).data;
      if (!result.text.trim()) {
        fallback++;
        await worker.setParameters({tessedit_pageseg_mode: '8'});
        result = (await worker.recognize(test.path)).data;
      }
      const text = result.text.trim();
      const equal = text.toLocaleLowerCase('ru-RU') === test.expected.toLocaleLowerCase('ru-RU');
      if (equal) matches++;
      console.log(`${index+1}. ${test.colour}: ${JSON.stringify(text)}; ожидается ${test.expected}; уверенность ${result.confidence}; ${equal ? 'совпало' : 'ОШИБКА'}`);
    }
  } finally { await worker.terminate(); }
  console.log(`Совпало без учёта регистра: ${matches}/${tests.length}; запасной режим: ${fallback}. Это тест одного архива, не проверка Android.`);
  if (matches !== tests.length) process.exitCode = 1;
})().catch(error => { console.error(error.message); process.exitCode = 1; });
