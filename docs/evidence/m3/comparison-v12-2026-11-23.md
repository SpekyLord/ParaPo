# Three-detector rerun on corrected v12 boxes — 2026-11-23

Exploratory, like the [v11 comparison](comparison-2026-11-23.md). A larger [5-fold cross-validation](cv-v12-2026-11-23.md) over all 38 photos supersedes this as the better evidence. Dataset: [v12](v12-box-correction-2026-11-23.md) (manifest sha `c2ee2c43…0d0`), same 32/3/3 split as v11. Protocol was written to `comparison-v12-2026-11-23/locked-plan.json` before any training or inference; no result below was re-tuned or re-run.

## Results (score ≥ 0.25, IoU ≥ 0.5, one-to-one matching, 3 signs per split)

| Split | Detector | Matched | Boxes ≥ 0.25 | AP50 |
| --- | --- | ---: | ---: | ---: |
| validation | YOLOv8n | 2/3 | 17 (15 false) | 0.461 |
| validation | SSD-Lite MobileNetV2 | 0/3 | 276 | 0.000 |
| validation | EfficientDet-Lite0 | 0/3 | 0 | 0.063 |
| test | YOLOv8n | 0/3 | 7 | 0.006 |
| test | SSD-Lite MobileNetV2 | 1/3 | 264 (263 false) | 0.024 |
| test | EfficientDet-Lite0 | 0/3 | 0 | 0.181 |

For reference, the earlier v11 run on the same validation photos: YOLO 2/3 (2 false), SSD 0/3 (253 false), EfficientDet 0/3 (0 boxes). Those models had different initialization and were scored on v11 boxes, so the two runs are not a before/after measurement of the box corrections.

## How to read this
- Each split has **3 signs**. One photo changes a score by a third; none of these differences is statistically meaningful, and there is **no winner**.
- **Validation is optimistic:** the same 3 photos chose each model's checkpoint (YOLO best-fitness and early stopping, SSD/EfficientDet lowest loss). **Test photos** were not used for selection or the threshold in this run, but they were viewed in earlier work, so they are not independent evidence.
- The 0.25 cutoff was originally picked for YOLO and reused for all. SSD and EfficientDet score outputs on very different scales, so counts at 0.25 are not a fair comparison; AP50 over ranked outputs is a little fairer but just as noisy (EfficientDet shows test AP50 0.18 with zero boxes above 0.25).
- Training signals: YOLO stopped early at epoch 13 (best epoch 8). EfficientDet's lowest validation loss was its last epoch (20), so it is likely undertrained. SSD's validation loss was erratic (best epoch 6, loss 6.75).
- Correcting boxes did not by itself make any model good: YOLO matched 2/3 on validation but 0/3 on test.

## Setup and differences from the v11 run
- YOLOv8n: official `yolov8n.pt` (sha `f59b3d83…83b36`, fetched with approval), 20 epochs max, batch 2, 320 px, seed 42, deterministic, patience 5, AMP **off** (the AMP check would download another checkpoint). The v11 run instead started from a locally fine-tuned v5 checkpoint. Selected `best.pt` sha `073bc420…b4d`. Inference uses the project's 320 px canonical-tensor path, conf 0.001, NMS IoU 0.7.
- SSD-Lite and EfficientDet: unchanged v11 recipes on v12 data. SSD epoch-6 checkpoint sha `d879d3f3…491`; EfficientDet `best.pth` sha `9677bf67…89b1a`.
- Initialization sources, hardware (RTX 4050), and the SSD scheduler warning are as in the v11 note.
- Two launch errors (a bad YOLO invocation and a missing SSD checkpoint folder) stopped those stages before any training; they were fixed and re-run with identical settings. EfficientDet ran once.

## Reproduce
Scripts take `--dataset v12`; runner scripts and logs are in the ignored `datasets/m3-samples/comparison-v12-2026-11-23/` (`run-v12-training.ps1`, `run-v12-training-2.ps1`, `results-validation/`, `results-test/`). Scoring uses `tools/compare_detectors_demo.py --dataset v12 --split <validation|test> --ssd … --eff … --yolo-weights …`.

Instructor acceptance of this comparison and its sample size is still unconfirmed.
