"""Prepare the local frozen train/validation photos for the SSD VOC loader."""

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image, ImageOps
import experiment

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--output", required=True)
parser.add_argument("--dataset", default="v11", help="frozen dataset version, e.g. v11 or v12")
args = parser.parse_args()
root = Path("datasets/m3-samples")
manifest = root / f"manifest-{args.dataset}.jsonl"
header, rows = experiment.validate_manifest(experiment.read_jsonl(manifest))
experiment.check_leakage(rows)
frozen = experiment.read_json(root / f"split-{args.dataset}.json")
if frozen.get("manifest_sha256") != experiment.sha256_file(manifest):
    raise experiment.InvalidInput("manifest differs from frozen split")
out = Path(args.output)
out.mkdir(parents=True, exist_ok=False)
for folder in ("Annotations", "JPEGImages", "ImageSets/Main"):
    (out / folder).mkdir(parents=True)
(out / "labels.txt").write_text("route_sign\n")
for split, filename in [("train", "trainval"), ("validation", "test")]:
    ids = []
    for row in rows:
        if row["split"] != split:
            continue
        sample_id = row["sample_id"]
        source = (root / row["image_ref"]).resolve()
        if not source.is_relative_to(root.resolve()) or not source.is_file():
            raise experiment.InvalidInput("invalid sample image reference")
        ids.append(sample_id)
        with Image.open(source) as image:
            ImageOps.exif_transpose(image).convert("RGB").save(
                out / "JPEGImages" / f"{sample_id}.jpg", quality=98
            )
        annotation = ET.Element("annotation")
        for sign in row["signs"]:
            obj = ET.SubElement(annotation, "object")
            ET.SubElement(obj, "name").text = "route_sign"
            ET.SubElement(obj, "difficult").text = "0"
            box = ET.SubElement(obj, "bndbox")
            for key, value in zip(("xmin", "ymin", "xmax", "ymax"), sign["box"]):
                ET.SubElement(box, key).text = str(value + 1)
        ET.ElementTree(annotation).write(out / "Annotations" / f"{sample_id}.xml")
    (out / "ImageSets/Main" / f"{filename}.txt").write_text("\n".join(ids) + "\n")
    print(f"{split}: {len(ids)} images")
