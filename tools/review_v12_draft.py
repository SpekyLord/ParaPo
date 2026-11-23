"""Diff a draft manifest against its base, validate boxes, and render review sheets.

Read-only on the manifests and images. Usage:
  python tools/review_v12_draft.py [base.jsonl] [draft.jsonl] [out_dir]
"""
import json
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1] / "datasets" / "m3-samples"
BASE = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "manifest-v11.jsonl"
DRAFT = Path(sys.argv[2]) if len(sys.argv) > 2 else ROOT / "manifest-v12-draft.jsonl"
OUT = Path(sys.argv[3]) if len(sys.argv) > 3 else ROOT / "review-v12-draft-2026-11-23"
TILE_W, COLS, ROWS = 900, 2, 2  # 4 photos per sheet


def load(path):
    rows = [json.loads(l) for l in path.read_text(encoding="utf8").splitlines() if l.strip()]
    return rows[0], {r["sample_id"]: r for r in rows[1:] if r["record_type"] == "sample"}


def iou(a, b):
    ix = max(0, min(a[2], b[2]) - max(a[0], b[0]))
    iy = max(0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return inter / union if union else 0.0


def diff_signs(old, new):
    """Greedy best-IoU pairing. Returns (unchanged, moved, deleted, added)."""
    pairs = sorted(
        ((iou(o["box"], n["box"]), i, j) for i, o in enumerate(old) for j, n in enumerate(new)),
        reverse=True,
    )
    used_o, used_n, matched = set(), set(), []
    for v, i, j in pairs:
        if v < 0.1 or i in used_o or j in used_n:
            continue
        used_o.add(i), used_n.add(j), matched.append((i, j, v))
    unchanged = [(i, j) for i, j, v in matched if old[i]["box"] == new[j]["box"]]
    moved = [(i, j, v) for i, j, v in matched if old[i]["box"] != new[j]["box"]]
    deleted = [i for i in range(len(old)) if i not in used_o]
    added = [j for j in range(len(new)) if j not in used_n]
    return unchanged, moved, deleted, added


def validate(sample, size):
    w, h = size
    issues, boxes = [], [s["box"] for s in sample["signs"]]
    for k, b in enumerate(boxes):
        if len(b) != 4 or not all(isinstance(v, (int, float)) for v in b):
            issues.append(f"sign {k}: malformed box {b}")
            continue
        x1, y1, x2, y2 = b
        if x1 >= x2 or y1 >= y2:
            issues.append(f"sign {k}: non-positive size {b}")
        if x1 < 0 or y1 < 0 or x2 > w or y2 > h:
            issues.append(f"sign {k}: outside {w}x{h} image {b}")
        if (x2 - x1) < 12 or (y2 - y1) < 8:
            issues.append(f"sign {k}: very small {x2 - x1}x{y2 - y1}")
        if (x2 - x1) * (y2 - y1) > 0.6 * w * h:
            issues.append(f"sign {k}: covers >60% of image")
    for a in range(len(boxes)):
        for b in range(a + 1, len(boxes)):
            if iou(boxes[a], boxes[b]) > 0.5:
                issues.append(f"signs {a}/{b}: overlap IoU {iou(boxes[a], boxes[b]):.2f}")
    return issues


def font(size):
    for name in ("arialbd.ttf", "arial.ttf", "DejaVuSans-Bold.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            pass
    return ImageFont.load_default()


def render(sample, old_signs, size_note):
    img = Image.open(ROOT / sample["image_ref"]).convert("RGB")
    w, h = img.size
    scale = TILE_W / w
    img = img.resize((TILE_W, round(h * scale)))
    d = ImageDraw.Draw(img)
    for s in old_signs:  # v11 boxes in red, changed samples only
        b = [v * scale for v in s["box"]]
        d.rectangle(b, outline=(230, 40, 40), width=2)
    for k, s in enumerate(sample["signs"]):
        b = [v * scale for v in s["box"]]
        d.rectangle(b, outline=(0, 220, 60), width=4)
        d.text((b[0] + 4, b[1] + 2), str(k), fill=(255, 255, 0), font=font(22), stroke_width=2, stroke_fill=(0, 0, 0))
    bar = 44
    tile = Image.new("RGB", (TILE_W, img.height + bar), (20, 20, 20))
    tile.paste(img, (0, bar))
    ImageDraw.Draw(tile).text(
        (8, 8), f"{sample['sample_id']}  [{sample['split']}]  {size_note}",
        fill=(255, 255, 255), font=font(26),
    )
    return tile


def sheet(tiles, path):
    per = COLS * ROWS
    paths = []
    for n in range(0, len(tiles), per):
        chunk = tiles[n:n + per]
        rows = [chunk[r * COLS:(r + 1) * COLS] for r in range(ROWS) if chunk[r * COLS:(r + 1) * COLS]]
        row_h = [max(t.height for t in r) for r in rows]
        canvas = Image.new("RGB", (COLS * TILE_W + (COLS + 1) * 8, sum(row_h) + (len(rows) + 1) * 8), (60, 60, 60))
        y = 8
        for r, rh in zip(rows, row_h):
            for c, t in enumerate(r):
                canvas.paste(t, (8 + c * (TILE_W + 8), y))
            y += rh + 8
        p = path.with_name(f"{path.stem}-{n // per + 1:02d}.jpg")
        canvas.save(p, quality=85)
        paths.append(p)
    return paths


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    _, base = load(BASE)
    _, draft = load(DRAFT)
    assert set(base) == set(draft), "sample id sets differ"
    report, changed_tiles, same_tiles = [], [], []
    totals = dict(moved=0, added=0, deleted=0, unchanged=0)
    for sid in sorted(draft):
        o, n = base[sid], draft[sid]
        size = Image.open(ROOT / n["image_ref"]).size
        un, mv, de, ad = diff_signs(o["signs"], n["signs"])
        text_changes = [
            (i, o["signs"][i]["visible_text"], n["signs"][j]["visible_text"])
            for i, j in [(i, j) for i, j, _ in mv] + un
            if o["signs"][i]["visible_text"] != n["signs"][j]["visible_text"]
        ]
        other = [k for k in set(o) | set(n) if k != "signs" and o.get(k) != n.get(k)]
        issues = validate(n, size)
        for key, val in (("moved", mv), ("added", ad), ("deleted", de), ("unchanged", un)):
            totals[key] += len(val)
        changed = bool(mv or de or ad)
        if changed or issues or other or text_changes:
            lines = [f"### {sid} ({n['split']}, {size[0]}x{size[1]}): {len(o['signs'])} -> {len(n['signs'])} signs"]
            for i, j, v in mv:
                ob, nb = o["signs"][i]["box"], n["signs"][j]["box"]
                lines.append(f"- moved: {ob} -> {nb} (IoU {v:.2f}, delta {[b - a for a, b in zip(ob, nb)]})")
            lines += [f"- added: {n['signs'][j]['box']} text={n['signs'][j]['visible_text']!r}" for j in ad]
            lines += [f"- deleted: {o['signs'][i]['box']} text={o['signs'][i]['visible_text']!r}" for i in de]
            lines += [f"- text changed on sign {i}: {a!r} -> {b!r}" for i, a, b in text_changes]
            lines += [f"- non-sign field changed: {k}" for k in other]
            lines += [f"- **validation**: {m}" for m in issues]
            report.append("\n".join(lines))
        if changed:
            note = f"{len(o['signs'])}->{len(n['signs'])} signs  mv{len(mv)} add{len(ad)} del{len(de)}  (red=v11)"
            changed_tiles.append(render(n, o["signs"], note))
        else:
            same_tiles.append(render(n, [], f"{len(n['signs'])} signs, boxes unchanged"))
    sheets = sheet(changed_tiles, OUT / "changed") + sheet(same_tiles, OUT / "unchanged")
    summary = (
        f"# v12 draft vs v11 diff\n\nBase: {BASE.name}  Draft: {DRAFT.name}\n"
        f"Signs: unchanged-box {totals['unchanged']}, moved {totals['moved']}, added {totals['added']}, deleted {totals['deleted']}\n"
        f"Samples with box changes: {len(changed_tiles)} of {len(draft)}\n\n"
        "Sheets: green = draft (v12) boxes with sign index; red = v11 boxes (changed samples only).\n\n"
        + "\n\n".join(report) + "\n"
    )
    (OUT / "diff-report.md").write_text(summary, encoding="utf8")
    print(summary)
    print("\n".join(str(p) for p in sheets))


if __name__ == "__main__":
    main()
