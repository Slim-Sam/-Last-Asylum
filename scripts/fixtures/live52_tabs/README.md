# Регрессии из живых отчётов1.0.52

Не app-ресурсы. Оригинальные диагностические JPEG без повторного кодирования:

| Файл | Источник `master/helper_data` |
|---|---|
| `lucius_skill_a.jpg` | decision_reports/report_257dfd42-d9c1-4076-a2af-7536823eccce_4cf0cae725e87d1330fe0570e8999a83a912fe3b8a37c44c17fd4f164804eece_2.zip → raw/000270/before.jpg |
| `lucius_skill_b.jpg` | decision_reports/report_b7cdfc29-72ce-4dc6-bb3a-0d1a36365e6b_00c85d99ec18ffe9c77f1df97f6633a922cacacbc005c402017b9a705955a6f7_1.zip → raw/000056/before.jpg |
| `error_1019.jpg` | decision_reports/report_1c9b4313-3462-455f-90e6-e8e117cc3e5b_53f6a40feca872f60dc6395885a1b29f8ed581edd3416e8d8daa4c73d830fd31_2.zip → raw/000269/before.jpg |
| `marlena_awaken_banner.jpg` | scans/screens_20261209_104416_c98ca975.zip → screens/cnn_step_1796784519865_27.jpg |
| `lucius_native_audit.json` | logs/log_20261209_104655_2beb921d.json → profile.steps[-1].skill_diagnostic (исходный720×1280 кадр) |

Полные manifest SHA и blob IDs — `helper_data/reviews/Разбор_отчётов_1.0.52.json`.

**Важное ограничение:** JPEG отчёта640×1138 не равен исходному720×1280 Bitmap.
На JPEG четвёртый badge читается лучше и прежний strict corroboration уже
работает. Его720-resize не воспроизводит исходный отказ. Поэтому тесты не
выдают успешное чтение JPEG за исправление нативного OCR.

В сохранённом native audit первые3 badge=11, четвёртый strict=-1;400-scale
положительно ошибается14, описание11/30 и выбран slot0. Тест чистого валидатора
подтверждает необходимость оптической проверки slot3, НЕ уровень11. Binary165
white mask недостаточно для восстановления RGB и более строгих185/205масок.

Новый маршрут выбора/чтения уровня проверяется в полном CNN/JVM-наборе на
прежней реальной заготовке `emulator49` с синтетическими ответными кадрами:
два исходных подтверждения, нажатие только сомнительного значка, два новых
чтения выбранного описания, отсутствие записи при любом отказе.
Это регрессия, не новая живая Android-приёмка и не независимая blind-выборка.
Модели не переобучены; исходные известные ошибки scene здесь не скрываются.
