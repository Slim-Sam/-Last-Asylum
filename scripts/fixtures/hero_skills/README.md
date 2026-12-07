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
