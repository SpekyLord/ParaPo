# M3 v12 sign-box correction (2026-11-23)

Boxes in 20 of 38 sample photos were manually corrected with `tools/sign-box-editor.html`, reviewed visually on contact sheets, and frozen as `manifest-v12.jsonl`. Data lives in the git-ignored `datasets/m3-samples/`.

## What changed
- 16 boxes moved, 7 added (all train photos), 1 deleted (image-04, train); 23 unchanged. Held-out photos only had boxes moved/tightened: image-32 (validation), image-29 and image-36 (test).
- All boxes pass bounds/size/overlap checks (`tools/review_v12_draft.py`). Diff and sheets: `datasets/m3-samples/review-v12-draft-2026-11-23/`.
- `visible_text` was blank on the draft's moved sign in image-03; restored from v11 ("UNGKA CPU"). Added signs have empty text, so v12 is boxes-only: do not use it for OCR text scoring.
- Splits are unchanged: `split-v12.json` is `split-v11.json` with the v12 hash; counts 32 train / 3 validation / 3 test.

## Lineage (nothing overwritten)
| file | role |
| --- | --- |
| `manifest-v11.jsonl` (sha `cfc40a40…ecf66`) | original, untouched; parent of v12 |
| `manifest-v12-draft.jsonl` | raw editor export; its header had a wrong parent hash, kept as-is |
| `manifest-v12.jsonl` (sha `c2ee2c43…0d0`) | frozen corrected dataset |
| `split-v11.json`, `split-v12.json` | frozen splits |

## Limits
- Corrected by the project owner only; no second annotator. Correcting boxes does not by itself show any model improves.
- The 6 validation/test photos have been seen in earlier experiments, so they are not fresh independent evidence.
- Earlier comparison results (`comparison-2026-11-23.md`) were scored against v11 boxes and are not comparable to v12 scores. The v12 rerun is in [comparison-v12-2026-11-23.md](comparison-v12-2026-11-23.md), and the larger 5-fold cross-validation is in [cv-v12-2026-11-23.md](cv-v12-2026-11-23.md). Whether the corrections helped is tested in [ab-v11-v12-2026-11-23.md](ab-v11-v12-2026-11-23.md): no clear difference.
