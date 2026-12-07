#!/usr/bin/env python3
"""
Field Survey Camera - post-processing with the Claude API (runs on a PC, never on the phone).

Input : an export ZIP from the app (Gallery > select > Share/Save ZIP bundle) or a folder with <base>.jpg + <base>.json
        (+ optional <base>_VOICE.m4a).
Output: <base>_AI.json per photo in the output folder, and ai_results.zip to import back into the app
        (Gallery > Import AI results). Original photos and records are never modified.

Requirements:  pip install anthropic pillow
Optional    :  pip install openai-whisper   (local, offline transcription of voice notes; needs ffmpeg)
API key     :  set ANTHROPIC_API_KEY in the environment (never put it in this file or the repo).

Usage:
  python analyze_export.py FieldSurvey_20261207.zip -o results/
  python analyze_export.py exported_folder/ -o results/ --model claude-sonnet-5-5 --dry-run

What the model is asked for: a short description, tags, and the positions of notable objects in the photo.
Positions are image coordinates only; the app turns them into bearings and ESTIMATED coordinates with its own
measured geometry. Nothing the model says is treated as a measurement.
"""
import argparse, base64, io, json, os, re, sys, tempfile, zipfile, datetime

SCHEMA = "fieldsurvey-ai/1"
BASE_RE = re.compile(r"^(\d{8}_\d{6}(?:_\d{2,})?)\.json$")
MAX_SIDE = 1568          # long side sent to the API; plenty for scene understanding, keeps cost and upload small

PROMPT = """You are helping annotate a field survey photo (historic mines, structures, terrain).
Recorded metadata (measured by the phone; do not contradict it, do not invent measurements):
{meta}

Return ONLY a JSON object, no prose, with exactly these keys:
{{"description": "<2-3 sentences: what is in the photo>",
  "tags": ["<short lowercase tags, max 8>"],
  "objects": [{{"label": "<what it is>", "x": <0..1 from LEFT edge>, "y": <0..1 from TOP edge>, "confidence": <0..1>}}],
  "notes": "<anything uncertain or worth checking in the field, or empty>"}}
List up to 8 notable objects (e.g. portal, shaft collar, headframe, building corner, chimney, ridge top),
with x/y at the object's centre in THIS image. If unsure, lower the confidence rather than guessing."""


def upright_jpeg(path):
    from PIL import Image, ImageOps
    im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
    im.thumbnail((MAX_SIDE, MAX_SIDE))
    buf = io.BytesIO(); im.save(buf, "JPEG", quality=85)
    return buf.getvalue()


def meta_text(rec, transcript):
    o, l, u, cam = rec.get("orientation", {}), rec.get("location", {}), rec.get("user", {}), rec.get("camera", {})
    lines = [
        f"time: {rec.get('time', {}).get('local_iso')}",
        f"position: {l.get('latitude')}, {l.get('longitude')} (accuracy {l.get('horizontal_accuracy_m')} m), altitude MSL {l.get('altitude_msl_m')} m",
        f"camera true bearing: {o.get('true_bearing_corrected_deg')} deg, elevation angle: {o.get('elevation_corrected_deg')} deg, roll: {o.get('roll_corrected_deg')} deg",
        f"field of view: {cam.get('horizontal_fov_deg')} x {cam.get('vertical_fov_deg')} deg, zoom {cam.get('zoom_ratio')}",
        f"title: {u.get('title')}", f"notes: {u.get('notes')}", f"field tags: {', '.join(u.get('tags') or [])}",
    ]
    if transcript: lines.append(f"voice note transcript: {transcript}")
    return "\n".join(lines)


def transcribe(path, model_cache={}):
    try:
        import whisper  # optional
    except ImportError:
        return None
    if "m" not in model_cache: model_cache["m"] = whisper.load_model("base")
    try: return model_cache["m"].transcribe(path)["text"].strip()
    except Exception as e: print(f"  voice transcription failed: {e}", file=sys.stderr); return None


def parse_reply(text):
    m = re.search(r"\{.*\}", text, re.S)
    if not m: raise ValueError("no JSON object in the reply")
    return json.loads(m.group(0))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("source", help="export .zip or folder")
    ap.add_argument("-o", "--out", default="ai_results", help="output folder")
    ap.add_argument("--model", default=os.environ.get("FSC_MODEL", "claude-sonnet-5-5"), help="Claude model id")
    ap.add_argument("--dry-run", action="store_true", help="show what would be sent, call nothing")
    ap.add_argument("--no-voice", action="store_true", help="skip voice transcription")
    a = ap.parse_args()

    os.makedirs(a.out, exist_ok=True)
    if zipfile.is_zipfile(a.source):
        # Extract only what is needed into a temporary folder that is always deleted afterwards (it holds photos,
        # GPS records and voice notes, so no copy may be left behind - also on errors and dry runs).
        with tempfile.TemporaryDirectory(prefix="fsc_") as work:
            wanted = re.compile(r"^\d{8}_\d{6}(?:_\d{2,})?(?:\.json|\.jpg|_VOICE\.m4a)$")
            with zipfile.ZipFile(a.source) as z:
                for info in z.infolist():
                    name = os.path.basename(info.filename)
                    if info.is_dir() or not wanted.match(name): continue
                    with z.open(info) as src, open(os.path.join(work, name), "wb") as dst: dst.write(src.read())
            run(a, work)
    else:
        run(a, a.source)


def run(a, work):
    client = None
    if not a.dry_run:
        try:
            import anthropic
        except ImportError:
            sys.exit("pip install anthropic pillow")
        if not os.environ.get("ANTHROPIC_API_KEY"): sys.exit("Set ANTHROPIC_API_KEY first.")
        client = anthropic.Anthropic()

    done = []
    for name in sorted(os.listdir(work)):
        m = BASE_RE.match(name)
        if not m: continue
        base = m.group(1); jpg = os.path.join(work, base + ".jpg")
        if not os.path.exists(jpg): continue
        rec = json.load(open(os.path.join(work, name), encoding="utf-8"))
        voice = os.path.join(work, base + "_VOICE.m4a")
        transcript = None if a.no_voice or not os.path.exists(voice) else transcribe(voice)
        prompt = PROMPT.format(meta=meta_text(rec, transcript))
        print(f"{base}: {'(dry run) ' if a.dry_run else ''}sending {MAX_SIDE}px image" + (" + transcript" if transcript else ""))
        if a.dry_run: print(prompt); continue
        img = base64.standard_b64encode(upright_jpeg(jpg)).decode()
        try:
            msg = client.messages.create(model=a.model, max_tokens=1500, messages=[{"role": "user", "content": [
                {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": img}},
                {"type": "text", "text": prompt}]}])
            reply = "".join(b.text for b in msg.content if getattr(b, "type", "") == "text")
            r = parse_reply(reply)
        except Exception as e:
            print(f"  failed: {e}", file=sys.stderr); continue
        objects = []
        for ob in r.get("objects", []):
            try:
                x, y = float(ob["x"]), float(ob["y"])
                if 0 <= x <= 1 and 0 <= y <= 1:
                    objects.append({"label": str(ob.get("label", "object")), "u": round(2 * x - 1, 4), "v": round(1 - 2 * y, 4),
                                    "confidence": ob.get("confidence")})
            except (KeyError, TypeError, ValueError): pass
        out = {"schema": SCHEMA, "capture_id": rec.get("capture_id"), "model": a.model,
               "created_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
               "description": r.get("description"), "tags": r.get("tags", [])[:8], "objects": objects,
               "notes": r.get("notes"), "voice_transcript": transcript}
        path = os.path.join(a.out, base + "_AI.json")
        json.dump(out, open(path, "w", encoding="utf-8"), indent=2, ensure_ascii=False)
        done.append(path); print(f"  {len(objects)} objects, tags: {', '.join(out['tags'])}")

    if done:
        zp = os.path.join(a.out, "ai_results.zip")
        with zipfile.ZipFile(zp, "w") as z:
            for p in done: z.write(p, os.path.basename(p))
        print(f"\nWrote {len(done)} result(s). Import {zp} in the app: Gallery > Import AI results.")


if __name__ == "__main__":
    main()
