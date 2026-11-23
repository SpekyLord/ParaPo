"""A/B: YOLOv8n trained on v11 vs v12 labels, same folds, recipe and seeds; scored on the same held-out photos.

Every run is scored against the corrected v12 boxes (primary) and the old v11 boxes (secondary).
Resumable: a run whose prediction file exists is skipped (infrastructure crashes only; never to re-roll a result).
"""
import argparse
import json
import shutil
from pathlib import Path

import cv2
import torch
from ultralytics import YOLO

import experiment
from check_export_parity import prepare_input, source_box
from run_yolo_demo import normalized_detections

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--cv-v11", required=True)
parser.add_argument("--cv-v12", required=True)
parser.add_argument("--seeds", type=int, nargs="+", default=[42, 7, 123])
parser.add_argument("--init", required=True, help="official yolov8n.pt")
parser.add_argument("--output", required=True)
args = parser.parse_args()

root = Path("datasets/m3-samples")
out = Path(args.output)
out.mkdir(parents=True, exist_ok=True)
arms = {"v11": Path(args.cv_v11), "v12": Path(args.cv_v12)}
folds = json.loads((arms["v12"] / "folds.json").read_text(encoding="utf8"))["folds"]
assert folds == json.loads((arms["v11"] / "folds.json").read_text(encoding="utf8"))["folds"], "fold mismatch"
truth = {n: {r["sample_id"]: r for r in experiment.validate_manifest(experiment.read_jsonl(root / f"manifest-{n}.jsonl"))[1]} for n in arms}


def predict(weights, ids):
    model = YOLO(str(Path(weights).resolve()))
    rows = []
    for sid in ids:
        pixels = cv2.imread(str((root / truth["v12"][sid]["image_ref"]).resolve()))
        result = model.predict(source=torch.from_numpy(prepare_input(pixels)), imgsz=320, rect=False,
                               conf=0.001, iou=0.7, max_det=300, device="0", verbose=False)[0]
        dets = normalized_detections(result.boxes)
        for d in dets:
            d["box"] = source_box(d["box"], pixels.shape[1], pixels.shape[0])
        rows.append({"sample_id": sid, "detections": [d for d in dets if experiment.validate_box(d["box"])]})
    return rows


for arm, cv in arms.items():
    for seed in args.seeds:
        for f, ids in folds.items():
            target = out / f"pred-{arm}-s{seed}-f{f}.jsonl"
            if target.exists():
                continue
            if arm == "v12" and seed == 42:  # already trained and predicted in the locked 5-fold run, identical recipe
                shutil.copyfile(Path(args.cv_v12) / f"results-fold{f}" / "YOLOv8n.jsonl", target)
                continue
            name = f"{arm}-s{seed}-f{f}"
            YOLO(str(Path(args.init).resolve())).train(
                data=str(cv / f"fold{f}" / "yolo" / "data.yaml"), epochs=20, batch=2, imgsz=320, seed=seed,
                deterministic=True, patience=100, workers=0, device=0, amp=False, plots=False,
                project=str((out / "runs").resolve()), name=name, exist_ok=False, verbose=False)
            rows = predict(out / "runs" / name / "weights" / "last.pt", ids)
            target.write_text("".join(json.dumps(r) + "\n" for r in rows), encoding="utf8")
            print("done", name, flush=True)

summary = {}
for arm in arms:
    for seed in args.seeds:
        pooled = [r for f in folds for r in experiment.read_jsonl(out / f"pred-{arm}-s{seed}-f{f}.jsonl")]
        assert {r["sample_id"] for r in pooled} == set(truth["v12"])
        for key in ("v12", "v11"):
            rows = [truth[key][r["sample_id"]] for r in pooled]
            m = experiment.detection_metrics(rows, pooled, score_threshold=0.25, iou_threshold=0.5)
            per_fold = {f: experiment.detection_metrics(
                [truth[key][i] for i in ids], [r for r in pooled if r["sample_id"] in set(ids)], 0.25, 0.5)["AP50"] for f, ids in folds.items()}
            summary[f"{arm}-s{seed}-vs-{key}"] = {"AP50": m["AP50"], "AP50_95": m["AP50_95"], "matched": m["true_positives_at_iou_threshold"],
                                                    "signs": m["ground_truth_signs"], "boxes": m["detections_at_score_threshold"], "per_fold_AP50": per_fold}
(out / "ab-summary.json").write_text(json.dumps(summary, indent=2), encoding="utf8")
print("\nAnswer key = corrected v12 boxes (primary)\n| seed | v11-trained AP50 | v12-trained AP50 | v11 matched | v12 matched |\n| --- | ---: | ---: | ---: | ---: |")
for seed in args.seeds:
    a, b = summary[f"v11-s{seed}-vs-v12"], summary[f"v12-s{seed}-vs-v12"]
    print(f"| {seed} | {a['AP50']} | {b['AP50']} | {a['matched']}/{a['signs']} | {b['matched']}/{b['signs']} |")
for key in ("v12", "v11"):
    for arm in arms:
        v = [summary[f"{arm}-s{s}-vs-{key}"]["AP50"] for s in args.seeds]
        print(f"{arm}-trained scored vs {key} boxes: mean AP50 {sum(v) / len(v):.3f} (min {min(v):.3f}, max {max(v):.3f})")
for s in args.seeds:
    pa, pb = summary[f"v11-s{s}-vs-v12"]["per_fold_AP50"], summary[f"v12-s{s}-vs-v12"]["per_fold_AP50"]
    print(f"seed {s}: folds where v12-trained > v11-trained: {sum(pb[f] > pa[f] for f in pa)}/{len(pa)}")
