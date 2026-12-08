# Offline training candidates — NOT application assets

`scene_multiscale_run01.bin` is an all-layer30-epoch multiscale fine-tuning result.
It is **REJECTED FOR DEPLOYMENT**: validation/safety/danger-detector gates did not
pass. The file is retained only to reproduce the recorded experiment and Java
export parity. Do not copy it into app assets or publish it as a working model.

Report: `../scene_multiscale_run01_report.json`.
The production `asylum_helper_apk/assets/scene_ui_cnn.bin` is unchanged.
Intermediate RGB tensors and30checkpoints are ignored under `.cache/scene_training`.
