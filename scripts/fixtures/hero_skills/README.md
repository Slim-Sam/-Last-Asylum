# Hero skill OCR fixtures

Lossless RGB copies of two player-provided screenshots from `screens.zip` (session
scan export); retained here because that attachment is not in the scan archives:

- `daskal.png`: `screens/cnn_step_1796624099791_24.jpg`, levels
  `[23,30,21,30,1]`, stars `[4,3,3,4,1]`, cap 30, support unlocked.
- `joker.png`: `screens/cnn_step_1796624499124_209.jpg`, levels
  `[8,8,8,8,0]`, stars `[2,2,1,1,0]`, cap 10, support locked.

The JVM suite additionally extracts Marlena and six SSR frames directly from
tracked video archives. Expected values were checked visually, not copied from OCR.
No generated raw RGB files or extracted videos should be committed.

Awakening fixtures from the same export (also tested resized to 720 px wide):

- `awaken_marlena.png`: `cnn_step_1796624005297_24.jpg`, awakening Lv.21.
- `awaken_artur.png`: `cnn_step_1796624144498_45.jpg`, awakening Lv.0.
- `awaken_cynthia.png`: `cnn_step_1796624276937_107.jpg`, awakening Lv.1.
- `awaken_anni.png`: `cnn_step_1796624322156_128.jpg`, awakening Lv.1.

## Zoya recovery frame (1.0.34)

`zoya_skill_360.jpg` is an unchanged original 360×640 JPEG from
`helper_data/scans/screens_20261207_201436_13aa3175.zip`, member
`screens/cnn_step_1796649203534_33.jpg` (archive Git blob
`1dbc706b50a1e46a209a9bb1ff194f7cfe6f40b1`). Visually verified SKILL:
levels `[24,24,24,24,1]`. This frame and the earlier Zoya failure belong to
**one training group**; neither is an independent final test. JVM regression
checks both classification and skill reading at native size and interpolated
720×1280; interpolation does not reconstruct original phone pixels.

## Robin SR recovery (1.0.39)

`robin_43.jpg` and `robin_74.jpg`: original 360×780 mini-JPEGs from
`screens_20261207_233950_4c3768a8.zip`, Git blob
`384836a9fa204c4a6b8af6a5eba3320f1d15e881`, members ending `_43.jpg`/`_74.jpg`.
These are the two real 1.0.38 stop frames, now regression data, not holdouts.
Physical icons: three combat Lv.2, two stars each, plus support Lv.1 at lower
right; cap 20. Schema logical slots remain 1/2/3/5: levels/stars
`[2,2,2,0,1]`, slot5 unlocked. Support is not discarded when fixing SR rarity.
The 720/1080 variants are interpolation only. Widths above 720 are normalized
for SR OCR to avoid border-search/sampling drift; JVM uses a bilinear Bitmap
stub, not Android's actual rasterizer. Missing non-selected icon is a negative
test: no invented default Lv.1. UR/SSR historical regressions run unchanged.
