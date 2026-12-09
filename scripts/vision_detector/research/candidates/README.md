# Offline training candidates — NOT application assets

All files in this directory are **REJECTED FOR DEPLOYMENT**.
Do not copy them into app assets or publish them as working models.

| Candidate | Experiment | Rejection |
|---|---|---|
| `scene_multiscale_run01.bin` | All-layer30-epoch shared-scale fine-tuning | Scene/safety/danger gates failed |
| `scene_multiscale_run02.bin` | Asymmetric veto retention, gate-first selection | Safety/scene regressions; zero lost danger cells did NOT preserve spatial veto coverage |
| `scene_multiscale_run03.bin` | Variable synthetic notifications/helper pills; nonzero .05 shared-feature update scale | Safety/scene/geometry gates failed |
| `scene_multiscale_run04.bin` | Full shared-feature updates, variable safety synthesis, conservative danger enclosure loss | Learned safety positives and .90 scene-retention gate failed |

Each completed experiment trained all14 tensors at96/144/192 with one set of
shared weights,30epochs and2160optimizer steps. These are not independent models
per input size. The files are retained solely for reproducibility and auditing.

Reports: `../scene_multiscale_run{01,02,03,04}_report.json`.
Actual Java runtime audits: `../scene_multiscale_run{02,03,04}_runtime.json`.
The disclosed five-frame test from run01 is now a regression set, not blind evidence.

The production `asylum_helper_apk/assets/scene_ui_cnn.bin` is unchanged.
Intermediate RGB tensors/checkpoints are ignored under `.cache/scene_training`.
