# Three-detector development comparison — 2026-11-23

This is an **exploratory desktop comparison**, not a held-out or phone benchmark. It compares three real detectors on the same previously inspected validation photos. It does not establish reliable roadside recognition or a general winner. The actual course rubric asks for an actual comparison of three related algorithms; it does not specify which three. Instructor acceptance of this detector comparison and its limited sample remains to be confirmed.

## Results

All models were evaluated against the v11 labels for `m3-image-28`, `m3-image-32`, and `m3-image-34`: three photos with one labeled sign each. At score ≥ 0.25 and one-to-one intersection-over-union ≥ 0.5:

| Detector | Matched signs | False detections | Precision | Recall | AP50 |
| --- | ---: | ---: | ---: | ---: | ---: |
| YOLOv8n v10 | 2/3 | 2 | 0.50 | 0.667 | 0.558 |
| SSD-Lite MobileNetV2 | 0/3 | 253 | 0 | 0 | 0.001 |
| EfficientDet-Lite0 | 0/3 | 0 | Not estimable | 0 | 0.011 |

AP50 uses ranked outputs, including predictions below 0.25, so it can be nonzero when no boxes pass that reporting threshold. The 0.25 reporting cutoff was previously selected for YOLO on this validation set and simply reused for the others; it is not a separately tuned threshold for them. The same local [metric code](../../../tools/experiment.py) was used for all three. A match requires a sign box to overlap its independent label at IoU 0.5; extra boxes count as false detections.

These three photos have been repeatedly inspected and used for model and threshold decisions. The older test photos have also been viewed in previous work. No test-set inference was used in the comparison above. A subsequent YOLO-only test replay was started before the work was interrupted; its outputs are stored locally, but the other two models were not compared on that split. There are too few independent examples to support general accuracy claims. The different initialization, training, image preparation, and non-maximum suppression below also limit direct comparison. This is a first actual comparison, not evidence that the candidates have received equally effective tuning. No timing, OCR, export parity, or on-phone measurements were made for SSD or EfficientDet.

## Models and procedure

- **YOLOv8n:** existing v10 checkpoint trained for 20 epochs on the 32 training photos, initialized from the earlier v5 checkpoint. Its previously saved validation predictions use 320-pixel letterboxing and NMS IoU 0.7. Checkpoint SHA-256: `1dbb60e46739199dedd1ec3ce7ec0fb858d9042a2a41f455bc4158ce7d0e12be`. Details: [earlier scanner evidence](../m4/scanner-2026-11-08.md).
- **SSD-Lite MobileNetV2:** [pytorch-ssd](https://github.com/qfgaohao/pytorch-ssd) commit `7a839cbc8c3fb39679856b4dc42a1ab19ec07581`; initialized from a Pascal VOC pretrained SSD checkpoint, then trained for 20 epochs with batch size 2, SGD, initial learning rate 0.001 and cosine schedule. Its standard augmentation and 300×300 resize differ from YOLO. The images were converted to upright JPEG at quality 98 for this loader; original files and manifests were not changed. The checkpoint with lowest recorded validation loss was epoch 11 (zero-based). Its score-ranked predictions use NMS IoU 0.45 and a 300-candidate cap. Selected checkpoint SHA-256: `3a542a67da1ddf6b0f5ae623fc83768e6d368727aa4c7e37c8ad5708cc90c0ed`.
- **EfficientDet-Lite0:** `tf_efficientdet_lite0` from [efficientdet-pytorch](https://github.com/rwightman/efficientdet-pytorch), initialized from its COCO pretrained weights, then trained on the same 32 photos for 20 epochs, batch size 2, AdamW at 0.0001. Images were resized directly to 320×320 with ImageNet normalization and no training augmentation. The minimum-validation-loss checkpoint was epoch 16 (one-based). Its NMS uses IoU 0.5 and a 100-detection cap. Selected checkpoint SHA-256: `26ee5544c8ea0c1f043399719c0fa0f5ffe09c412100009eb0bd0de235caad4a`.

All training used an RTX 4050 laptop GPU and seed 42. Different detector-specific settings, checkpoint initializations and validation-loss selection make the results descriptive, not a controlled measurement of architecture alone. The SSD trainer's scheduler warning indicates it steps before the optimizer, skipping the first scheduled learning-rate value. CUDA settings do not guarantee bit-for-bit repeatability.

Manifest SHA-256: `cfc40a407540dbb12b5e8d77e44e8b93e1efed6dd9d62ae85380a1df310ecf66`; split SHA-256: `1522d8028a64042c66d9b802a4b4d76e5119180f2749a0b5fcbcff89dbe3dab8`. Local raw predictions, metrics, checkpoints, prepared images and training histories are under the ignored `datasets/m3-samples/` directory; photos and weights are not in Git. The SSD pretrained checkpoint was obtained from a third-party archive (SHA-256 `b0d1ac2cdbf3c241ba837f51eeeebc565ea37b95b7258e2604506a2f991e398a4`); its redistribution terms were not established, so it remains local.

## Reproduction in this workspace

The frozen manifest and local sample images are required. The scripts create new output directories and do not modify the frozen files. The optional dependencies and SSD checkout are in the ignored local dataset directory. For this run, PyTorch was `2.11.0+cu128`, torchvision `0.26.0+cu128`, effdet `0.4.1`, and timm `1.0.31`. The official EfficientDet-Lite0 initialization SHA-256 is `dfacfc78bef941781ac3f3e55d323c17d1dd266f885d9334570ad83fedb77757`.

```powershell
$py = 'datasets/m3-samples/.venv-v6/Scripts/python.exe'
$env:PYTHONPATH = (Resolve-Path 'datasets/m3-samples/comparison-deps-2026-11-23').Path
& $py tools/prepare_ssd_comparison.py --output datasets/m3-samples/comparison-voc-new
& $py tools/train_efficientdet_demo.py --output datasets/m3-samples/runs/efficientdet-new
& $py tools/compare_detectors_demo.py --output datasets/m3-samples/runs/comparison-new
```

The comparison script intentionally uses the recorded checkpoints and YOLO predictions, not `efficientdet-new`. The local SSD trainer was patched only to seed Python, NumPy and PyTorch to 42 and replace NumPy's heterogeneous `random.choice(self.sample_options)` with `self.sample_options[random.randint(len(self.sample_options))]`; the latter is required by the installed NumPy. It was run from its checkout with `--dataset_type voc --net mb2-ssd-lite --pretrained_ssd models/mb2-ssd-lite-mp-0_686.pth --batch_size 2 --num_epochs 20 --validation_epochs 1 --num_workers 0 --lr 0.001 --scheduler cosine --t_max 20`, with the prepared VOC directory as both `--datasets` and `--validation_dataset`. Its `test.txt` contains validation IDs only, not the frozen test split. Capture the output log and use a fresh checkpoint directory when rerunning.

The comparison helper was rerun against the saved checkpoints and produced the same counts and metrics. The new scanner reselection regression passed on the Pixel emulator and Tecno KJ8; this is an interaction fix, not a measured OCR improvement.
