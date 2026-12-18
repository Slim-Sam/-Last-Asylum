# Saved 1.0.35 route failures (recovery/regression fixtures)

These are the **unchanged original 360×640 JPEG bytes** from the player's
`helper_data/scans/screens_20261207_212418_14abcd27.zip` (Git blob
`673a6157b5393d1137533137ecc14733ae3c38a8`). Archive members have the same
basenames under `screens/`. SHA-256, manually checked scene labels, and groups
are in `manifest.json`.

The three sessions stop at the **actually open Arthur awakening tab** because
its confidence is below .75. All Arthur sessions form **one recovery group**;
none is an independent holdout after calibration. The set also retains his
stats, stars and skills, Marlena stats/awakening, Daskal stats, and roster views.

Python tests cover original/interpolated 720px width and brightness .9/1/1.1.
JVM tests cover both widths, exact scene classification, three sequences through
the real step-9 handler, and fail-closed behaviour for synthetic confidence
.70/.74999. Interpolating these JPEGs does **not** restore the missing original
720×1280 phone pixels. This is not a full on-device roster sweep.
