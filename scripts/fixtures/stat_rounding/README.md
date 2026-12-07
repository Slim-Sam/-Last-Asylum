# Zoya health +3 rounding regression

`zoya_health_plus3.jpg` is the unchanged original 360×780 JPEG from
`helper_data/scans/screens_20261207_214953_97a36d50.zip` (Git blob
`2624759d578ace2d277bd66a06840786ded9d30e`), member
`screens/cnn_step_1796654986395_21.jpg`.

Visually checked total 7,800,852, component sum 7,800,849, difference +3.
The player explicitly raised the absolute-stat rounding tolerance from 2 to 3
AFTER reviewing this failure. Preserve all numbers; do not adjust rows to fit.
JVM test checks the original 360×780 JPEG. A trial interpolating this compressed
thumbnail to 720×1560 returned null in the existing OCR reader; it is not a
substitute for the original phone capture. That unrelated OCR limitation is
not fixed by changing the rounding tolerance and is not claimed as passing.
