import experiment
from effdet.bench import DetBenchPredict
from effdet import create_model
import argparse
import sys
import json
import hashlib
from pathlib import Path
import numpy as np
import torch
from PIL import Image, ImageOps

parser = argparse.ArgumentParser(
    description="Compare three saved detectors on one split of a frozen dataset"
)
parser.add_argument("--output", required=True, help="new output directory")
parser.add_argument("--dataset", default="v11", help="frozen dataset version, e.g. v11 or v12")
parser.add_argument("--split", default="validation", choices=("validation", "test"))
parser.add_argument("--fold-file", help="cross-validation folds JSON; score only the --fold holdout photos")
parser.add_argument("--fold", type=int, default=0)
parser.add_argument("--ssd", help="SSD .pth checkpoint (default: recorded v11 run)")
parser.add_argument("--eff", help="EfficientDet best.pth (default: recorded v11 run)")
parser.add_argument("--yolo-weights", help="YOLO .pt to run here; omit to reuse the recorded v11 predictions")
args = parser.parse_args()
root = Path("datasets/m3-samples")
sys.path.insert(0, str(root / "comparison-pytorch-ssd-2026-11-23"))
from vision.ssd.mobilenet_v2_ssd_lite import (
    create_mobilenetv2_ssd_lite,
    create_mobilenetv2_ssd_lite_predictor,
)

manifest = root / f"manifest-{args.dataset}.jsonl"
frozen = json.loads((root / f"split-{args.dataset}.json").read_text(encoding="utf8"))
if hashlib.sha256(manifest.read_bytes()).hexdigest() != frozen["manifest_sha256"]:
    raise ValueError("manifest differs from frozen split")
_, allrows = experiment.validate_manifest(experiment.read_jsonl(manifest))
if args.fold_file:
    holdout = set(json.loads(Path(args.fold_file).read_text(encoding="utf8"))["folds"][str(args.fold)])
    rows = [r for r in allrows if r["sample_id"] in holdout]
else:
    rows = [r for r in allrows if r["split"] == args.split]
print("images", len(rows), flush=True)
ssdpath = Path(args.ssd) if args.ssd else root / "runs/ssd-mobilenetv2-2026-11-23/mb2-ssd-lite-Epoch-11-Loss-6.3574442863464355.pth"
net = create_mobilenetv2_ssd_lite(2, is_test=True)
net.load(str(ssdpath))
predictor = create_mobilenetv2_ssd_lite_predictor(
    net, candidate_size=300, device=torch.device("cuda")
)
effpath = Path(args.eff) if args.eff else root / "runs/efficientdet-lite0-2026-11-23/best.pth"
model = create_model(
    "tf_efficientdet_lite0", num_classes=1, pretrained=False, pretrained_backbone=False
)
model.load_state_dict(torch.load(effpath, map_location="cpu", weights_only=True))
eff = DetBenchPredict(model).cuda().eval()
ssdout = []
effout = []
for row in rows:
    with Image.open(root / row["image_ref"]) as im:
        im = ImageOps.exif_transpose(im).convert("RGB")
        w, h = im.size
        rgb = np.array(im)
        boxes, labels, scores = predictor.predict(rgb, top_k=300, prob_threshold=0.001)
        det = []
        for b, s in zip(boxes.tolist(), scores.tolist()):
            b = [max(0, min(w if j % 2 == 0 else h, float(v))) for j, v in enumerate(b)]
            if experiment.validate_box(b):
                det.append({"box": b, "score": s})
        ssdout.append({"sample_id": row["sample_id"], "detections": det})
        arr = np.asarray(im.resize((320, 320), Image.Resampling.BILINEAR), dtype=np.float32) / 255
        arr = (arr - np.array([0.485, 0.456, 0.406], dtype=np.float32)) / np.array(
            [0.229, 0.224, 0.225], dtype=np.float32
        )
        x = torch.from_numpy(arr.transpose(2, 0, 1).copy()).unsqueeze(0).cuda()
        with torch.no_grad():
            pred = eff(x)[0].cpu().tolist()
        det = []
        for x1, y1, x2, y2, score, cls in pred:
            b = [
                max(0, min(w, x1 * w / 320)),
                max(0, min(h, y1 * h / 320)),
                max(0, min(w, x2 * w / 320)),
                max(0, min(h, y2 * h / 320)),
            ]
            if score >= 0.001 and experiment.validate_box(b):
                det.append({"box": b, "score": score})
        effout.append({"sample_id": row["sample_id"], "detections": det})
        print(
            row["sample_id"],
            "SSD",
            len(ssdout[-1]["detections"]),
            "EfficientDet",
            len(det),
            flush=True,
        )
if args.yolo_weights:
    # Same canonical-tensor path as tools/run_yolo_demo.py (320 px, conf 0.001, NMS IoU 0.7).
    import cv2
    from ultralytics import YOLO
    from check_export_parity import prepare_input, source_box
    from run_yolo_demo import normalized_detections

    yolo_model = YOLO(str(Path(args.yolo_weights).resolve()))
    yolo = []
    for row in rows:
        pixels = cv2.imread(str((root / row["image_ref"]).resolve()))
        result = yolo_model.predict(
            source=torch.from_numpy(prepare_input(pixels)), imgsz=320, rect=False,
            conf=0.001, iou=0.7, max_det=300, device="0", verbose=False,
        )[0]
        dets = normalized_detections(result.boxes)
        for d in dets:
            d["box"] = source_box(d["box"], pixels.shape[1], pixels.shape[0])
        yolo.append({"sample_id": row["sample_id"], "detections": [d for d in dets if experiment.validate_box(d["box"])]})
else:
    yolo = experiment.read_jsonl(
        root / "runs/scanner-canonical-v11-2026-11-08/predictions-validation.jsonl"
    )
out = Path(args.output)
out.mkdir(parents=True, exist_ok=False)
expected_ids = {row["sample_id"] for row in rows}
if len(yolo) != len(rows) or {row["sample_id"] for row in yolo} != expected_ids:
    raise ValueError("YOLO predictions do not cover the frozen split")
summary = {}
for name, data in [("YOLOv8n", yolo), ("SSD MobileNetV2", ssdout), ("EfficientDet-Lite0", effout)]:
    metrics = experiment.detection_metrics(rows, data, score_threshold=0.25, iou_threshold=0.5)
    summary[name] = metrics
    (out / (name.replace(" ", "-") + ".jsonl")).write_text(
        "".join(json.dumps(r) + "\n" for r in data), encoding="utf8"
    )
record = {"dataset": args.dataset, "split": args.split, "manifest_sha256": frozen["manifest_sha256"],
          "checkpoint_ssd": str(ssdpath), "checkpoint_efficientdet": str(effpath),
          "checkpoint_yolo": args.yolo_weights, "summary": summary}
print(json.dumps(record, indent=2))
(out / "summary.json").write_text(json.dumps(record, indent=2))
