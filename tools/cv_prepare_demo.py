"""Build k seeded cross-validation folds over a frozen manifest and per-fold YOLO/VOC datasets.

Every photo is held out exactly once. Reuses the already-prepared yolo-<ds> and comparison-voc-<ds> folders.
"""
import argparse
import hashlib
import json
import random
import shutil
import xml.etree.ElementTree as ET
from pathlib import Path

from PIL import Image, ImageOps

import experiment

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--dataset", default="v12")
parser.add_argument("--k", type=int, default=5)
parser.add_argument("--seed", type=int, default=42)
parser.add_argument("--yolo-src", required=True, help="prepared YOLO dataset folder (has sample-map.json)")
parser.add_argument("--output", required=True, help="new output directory")
args = parser.parse_args()

root = Path("datasets/m3-samples")
manifest = root / f"manifest-{args.dataset}.jsonl"
_, rows = experiment.validate_manifest(experiment.read_jsonl(manifest))
ids = sorted(r["sample_id"] for r in rows)
random.Random(args.seed).shuffle(ids)
folds = {str(i): sorted(ids[i::args.k]) for i in range(args.k)}
assert sorted(sum(folds.values(), [])) == sorted(ids) and len({x for v in folds.values() for x in v}) == len(ids)

out = Path(args.output)
out.mkdir(parents=True, exist_ok=False)
(out / "folds.json").write_text(json.dumps({
    "dataset": args.dataset, "manifest_sha256": hashlib.sha256(manifest.read_bytes()).hexdigest(),
    "seed": args.seed, "k": args.k, "folds": folds}, indent=2) + "\n", encoding="utf8")

yolo_src = Path(args.yolo_src)
by_id = {r["sample_id"]: r for r in rows}


def write_voc(sid, v):
    """Same conversion as tools/prepare_ssd_comparison.py: upright JPEG q98, 1-based VOC boxes."""
    with Image.open(root / by_id[sid]["image_ref"]) as im:
        ImageOps.exif_transpose(im).convert("RGB").save(v / "JPEGImages" / f"{sid}.jpg", quality=98)
    ann = ET.Element("annotation")
    for sign in by_id[sid]["signs"]:
        obj = ET.SubElement(ann, "object")
        ET.SubElement(obj, "name").text = "route_sign"
        ET.SubElement(obj, "difficult").text = "0"
        box = ET.SubElement(obj, "bndbox")
        for key, value in zip(("xmin", "ymin", "xmax", "ymax"), sign["box"]):
            ET.SubElement(box, key).text = str(value + 1)
    ET.ElementTree(ann).write(v / "Annotations" / f"{sid}.xml")


sample_map = {m["sample_id"]: m for m in json.loads((yolo_src / "sample-map.json").read_text(encoding="utf8"))}
for f, hold in folds.items():
    hold = set(hold)
    y, v = out / f"fold{f}" / "yolo", out / f"fold{f}" / "voc"
    for part in ("train", "validation"):
        (y / "images" / part).mkdir(parents=True)
        (y / "labels" / part).mkdir(parents=True)
    for folder in ("Annotations", "JPEGImages", "ImageSets/Main"):
        (v / folder).mkdir(parents=True)
    (v / "labels.txt").write_text("route_sign\n")
    split_ids = {"train": [], "validation": []}
    for sid, m in sample_map.items():
        part = "validation" if sid in hold else "train"
        split_ids[part].append(sid)
        image = yolo_src / "images" / m["split"] / m["image"]
        shutil.copyfile(image, y / "images" / part / m["image"])
        shutil.copyfile(yolo_src / "labels" / m["split"] / (Path(m["image"]).stem + ".txt"), y / "labels" / part / (Path(m["image"]).stem + ".txt"))
        write_voc(sid, v)
    (v / "ImageSets/Main/trainval.txt").write_text("\n".join(sorted(split_ids["train"])) + "\n")
    (v / "ImageSets/Main/test.txt").write_text("\n".join(sorted(split_ids["validation"])) + "\n")
    (y / "data.yaml").write_text(
        f"path: {json.dumps(y.resolve().as_posix())}\ntrain: images/train\nval: images/validation\nnc: 1\nnames: [route_sign]\n",
        encoding="utf-8")
    print(f"fold {f}: train {len(split_ids['train'])}, holdout {len(split_ids['validation'])}")
