# Отчёты после обновления до 1.0.55: Хастар

* `11a9.jpg` — `master/helper_data/decision_reports/report_11a93c8d-c888-41f9-bc75-ae517ca0830c_bf3d8742161847524deeed41e218bdb0bb677ae99283a269735335daded94b1d_1.zip`, `raw/000039/before.jpg`, SHA256 `3afe8258ab4e74db78c6b4bc6484982a05d10ea792777517fe18640b3a5e23d9`.
* `7c81.jpg` — `master/helper_data/decision_reports/report_7c819a03-3f5f-4bfb-b29d-637794eca4f9_c20fe9ccdd6359587f8fc659d86c256909e36ec9dc941605b10211bc840e51a8_1.zip`, `raw/000060/before.jpg`, SHA256 `e0222805e3523f5cae2ce483918d8443dc8b6436cefecf3e4cc163e5ed6651d6`.
* `*_native_audit.json` — `profile.steps[].skill_diagnostic` из `master/helper_data/logs/log_20261209_172604_cf6c9781.json`, SHA256 исходного журнала `72b9fca54381db61965afe7adb97c2dc703357bfa09df6a4ed4450fe20b53f44`; сохранены поля, кроме массивов `native_white_mask`, которые здесь не нужны. Эти данные получены с исходного bitmap 720×1280; сами RGB не сохранены. Шаги 39 и 60.

JPEG отчёта имеет ширину 640 и не является исходным native RGB. Для тестов ответные кадры с перенесённой рамкой выбора синтезируются из этих JPEG; описание осталось Lv.5/30 и не является реальным изображением после нажатия. Подстановка native audit в функции, работающие с JPEG, — гибридная проверка, не доказательство реальной работы на устройстве или полного обхода.
