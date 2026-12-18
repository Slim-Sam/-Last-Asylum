# Scene-model input-size regression

`griffith_skill_stop_360.jpg` is the original, unmodified **360×640 diagnostic JPEG**
from `screens/cnn_step_1796742562169_68.jpg` inside
`helper_data/scans/screens_20261208_220933_da3cfe11.zip`, remote commit
`710d2a039052d24c85a5e37d4bbf09f0ba9b017e` (installed helper 1.0.50).

SHA256: `ee21560c5dbb57a537a93b7540f4359562d1bd9a3c35c1f7c63d7f1da346eb18`.

Visually reviewed screen: Griffith, **HERO_CARD_SKILL**. Source log/session and
native 720×1280 diagnostics are documented in
`helper_data/reviews/Аудит_1.0.50_Гриффит_и_качество_кадров.md`.
This is a failure/research fixture, not an independent holdout and not a recovered
native image. Do not claim its model scores reproduce the native live capture.
It is NOT used to train or relabel heroes/squads in this change.

`SceneInputSizeTest.java` evaluates this and existing route fixtures
at 96×128, 144×192 and 192×256. Larger inputs reuse the original weights without
retraining; quality is not monotonic. The current runtime retries 144/192 automatically on the SAME bitmap only when
standard inference is uncertain. Both alternatives must confidently agree;
otherwise their scene guesses are not used. Accepted recovery keeps standard
navigation/substate evidence and all attempted danger vetoes. A new independent
capture must confirm a recovered scene before the route can advance. There is
no manual-resolution setting; `forInputWidth` remains an offline probe helper.
