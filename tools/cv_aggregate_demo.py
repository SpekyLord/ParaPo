"""Pool per-fold held-out predictions of the three detectors and report pooled metrics with Wilson intervals."""
import argparse
import json
import math
import random
from pathlib import Path

import experiment

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--cv-dir", required=True, help="folder holding folds.json and results-fold<k>/")
args = parser.parse_args()
cv = Path(args.cv_dir)
meta = json.loads((cv / "folds.json").read_text(encoding="utf8"))
_, rows = experiment.validate_manifest(experiment.read_jsonl(Path("datasets/m3-samples") / f"manifest-{meta['dataset']}.jsonl"))
by_id = {r["sample_id"]: r for r in rows}
MODELS = ["YOLOv8n", "SSD-MobileNetV2", "EfficientDet-Lite0"]


def wilson(k, n, z=1.96):
    if n == 0:
        return (None, None)
    p = k / n
    d = 1 + z * z / n
    c = (p + z * z / (2 * n)) / d
    h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / d
    return (round(c - h, 3), round(c + h, 3))


summary = {}
pooled_by_model = {}
for m in MODELS:
    pooled, per_fold = [], {}
    for f in meta["folds"]:
        data = experiment.read_jsonl(cv / f"results-fold{f}" / f"{m}.jsonl")
        pooled += data
        per_fold[f] = experiment.detection_metrics([by_id[d["sample_id"]] for d in data], data, score_threshold=0.25, iou_threshold=0.5)
    assert {d["sample_id"] for d in pooled} == set(by_id), "every photo must be held out exactly once"
    s = experiment.detection_metrics([by_id[d["sample_id"]] for d in pooled], pooled, score_threshold=0.25, iou_threshold=0.5)
    s["recall_wilson95"] = wilson(s["true_positives_at_iou_threshold"], s["ground_truth_signs"])
    s["per_fold_matched"] = {f: f"{v['true_positives_at_iou_threshold']}/{v['ground_truth_signs']}" for f, v in per_fold.items()}
    s["per_fold_AP50"] = {f: v["AP50"] for f, v in per_fold.items()}
    summary[m] = s
    pooled_by_model[m] = {d["sample_id"]: d for d in pooled}

# Photo-level bootstrap of pooled AP50 (same resampled photos for every model); copies get unique ids.
rng = random.Random(42)
ids = sorted(by_id)
boot = {m: [] for m in MODELS}
for _ in range(300):
    pick = [rng.choice(ids) for _ in ids]
    rs = [dict(by_id[sid], sample_id=f"{sid}#{i}") for i, sid in enumerate(pick)]
    for m in MODELS:
        pr = [dict(pooled_by_model[m][sid], sample_id=f"{sid}#{i}") for i, sid in enumerate(pick)]
        boot[m].append(experiment.detection_metrics(rs, pr, score_threshold=0.25, iou_threshold=0.5)["AP50"] or 0.0)
for m in MODELS:
    v = sorted(boot[m])
    summary[m]["AP50_bootstrap95"] = (round(v[7], 3), round(v[292], 3))
for a, b in (("YOLOv8n", "SSD-MobileNetV2"), ("YOLOv8n", "EfficientDet-Lite0"), ("EfficientDet-Lite0", "SSD-MobileNetV2")):
    print(f"bootstrap: P(AP50 {a} > {b}) = {sum(x > y for x, y in zip(boot[a], boot[b])) / 300:.2f}")
(cv / "cv-summary.json").write_text(json.dumps({"folds_sha": meta["manifest_sha256"], "summary": summary}, indent=2), encoding="utf8")
print("| Detector | Matched | Boxes >= 0.25 | Precision | Recall (95% Wilson) | AP50 | AP50-95 |\n| --- | ---: | ---: | ---: | --- | ---: | ---: |")
for m, s in summary.items():
    p = s["precision_at_thresholds"]
    print(f"| {m} | {s['true_positives_at_iou_threshold']}/{s['ground_truth_signs']} | {s['detections_at_score_threshold']} | "
          f"{'n/a' if p is None else round(p, 3)} | {round(s['recall_at_thresholds'], 3)} {s['recall_wilson95']} | {s['AP50']} | {s['AP50_95']} |")
for m, s in summary.items():
    print(m, "per-fold matched", s["per_fold_matched"], "AP50", s["per_fold_AP50"])
