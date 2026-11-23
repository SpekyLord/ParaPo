from pathlib import Path
import argparse
import hashlib
import json
import random
import time
import numpy as np
from PIL import Image, ImageOps
import torch
from effdet import create_model
from effdet.bench import DetBenchTrain

parser = argparse.ArgumentParser(
    description="Train EfficientDet-Lite0 on the local frozen development split"
)
parser.add_argument("--output", required=True, help="new output directory")
parser.add_argument("--dataset", default="v11", help="frozen dataset version, e.g. v11 or v12")
parser.add_argument("--fold-file", help="cross-validation folds JSON; holdout fold becomes the validation set")
parser.add_argument("--fold", type=int, default=0)
args = parser.parse_args()
root = Path("datasets/m3-samples")
output = Path(args.output)
output.mkdir(parents=True, exist_ok=False)
manifest = root / f"manifest-{args.dataset}.jsonl"
frozen = json.loads((root / f"split-{args.dataset}.json").read_text(encoding="utf8"))
if hashlib.sha256(manifest.read_bytes()).hexdigest() != frozen["manifest_sha256"]:
    raise ValueError("manifest differs from frozen split")
seed = 42
random.seed(seed)
np.random.seed(seed)
torch.manual_seed(seed)
torch.cuda.manual_seed_all(seed)
rows = [
    json.loads(x) for x in manifest.read_text(encoding="utf8").splitlines()
][1:]
if args.fold_file:
    holdout = set(json.loads(Path(args.fold_file).read_text(encoding="utf8"))["folds"][str(args.fold)])
    for row in rows:
        row["split"] = "validation" if row["sample_id"] in holdout else "train"
prepared = {}
for row in rows:
    if row["split"] not in ("train", "validation"):
        continue
    with Image.open(root / row["image_ref"]) as im:
        image = ImageOps.exif_transpose(im).convert("RGB")
        w, h = image.size
        a = np.asarray(image.resize((320, 320), Image.Resampling.BILINEAR), dtype=np.float32) / 255
        a = (a - np.array([0.485, 0.456, 0.406], dtype=np.float32)) / np.array(
            [0.229, 0.224, 0.225], dtype=np.float32
        )
        x = torch.from_numpy(a.transpose(2, 0, 1).copy())
        b = torch.tensor(
            [
                [
                    s["box"][1] * 320 / h,
                    s["box"][0] * 320 / w,
                    s["box"][3] * 320 / h,
                    s["box"][2] * 320 / w,
                ]
                for s in row["signs"]
            ],
            dtype=torch.float32,
        )
        prepared.setdefault(row["split"], []).append((x, b))
model = create_model("tf_efficientdet_lite0", pretrained=False, pretrained_backbone=False)
model.load_state_dict(
    torch.load(
        root / "comparison-deps-2026-11-23/tf_efficientdet_lite0-dfacfc78.pth",
        map_location="cpu",
        weights_only=True,
    )
)
model.reset_head(num_classes=1)
bench = DetBenchTrain(model, create_labeler=True).cuda()
opt = torch.optim.AdamW(bench.parameters(), lr=0.0001)
log = []
best = float("inf")
started = time.time()


def batch(rows):
    images = torch.stack([r[0] for r in rows]).cuda()
    maxn = max(len(r[1]) for r in rows)
    box = torch.full((len(rows), maxn, 4), -1.0, device="cuda")
    cls = torch.full((len(rows), maxn), -1.0, device="cuda")
    for i, (_, b) in enumerate(rows):
        box[i, : len(b)] = b.cuda()
        cls[i, : len(b)] = 1
    return images, {
        "bbox": box,
        "cls": cls,
        "img_scale": torch.ones(len(rows), device="cuda"),
        "img_size": torch.tensor([[320.0, 320.0]] * len(rows), device="cuda"),
    }


for epoch in range(20):
    bench.train()
    random.shuffle(prepared["train"])
    losses = []
    for i in range(0, len(prepared["train"]), 2):
        x, t = batch(prepared["train"][i : i + 2])
        opt.zero_grad()
        loss = bench(x, t)["loss"]
        loss.backward()
        opt.step()
        losses.append(loss.item())
    bench.eval()
    vals = []
    with torch.no_grad():
        for r in prepared["validation"]:
            x, t = batch([r])
            vals.append(bench(x, t)["loss"].item())
    v = sum(vals) / len(vals)
    entry = {
        "epoch": epoch + 1,
        "train_loss": sum(losses) / len(losses),
        "validation_loss": v,
        "seconds": time.time() - started,
    }
    log.append(entry)
    if v < best:
        best = v
        torch.save(model.state_dict(), output / "best.pth")
    torch.save(model.state_dict(), output / "last.pth")  # cross-validation uses the final epoch, no selection
    (output / "training.json").write_text(json.dumps(log, indent=2))
    print(json.dumps(entry), flush=True)
