#!/usr/bin/env python3
"""
Field Survey Camera - post-processing with the Claude API (runs on a PC, never on the phone).

Input : an export ZIP from the app (Gallery > select > Share/Save ZIP bundle) or a folder of exported <base>.jpg photos (a .json beside a photo is used if there is one)
        (+ optional <base>_VOICE.m4a).
Output: <base>_AI.json per photo in the output folder, and ai_results.zip to import back into the app
        (Gallery > Import AI results). Original photos and records are never modified.

Requirements:  pip install anthropic pillow
Optional    :  pip install openai-whisper   (local, offline transcription of voice notes; needs ffmpeg)
API key     :  set ANTHROPIC_API_KEY in the environment (never put it in this file or the repo).

Usage:
  python analyze_export.py FieldSurvey_20261207.zip -o results/
  python analyze_export.py exported_folder/ -o results/ --model claude-sonnet-5-5 --dry-run
  python analyze_export.py export.zip -o results/ --no-location --no-notes      # send less
Before anything is uploaded the script prints what will be sent and asks for confirmation (or pass --yes).

What the model is asked for: a short description, tags, and the positions of notable objects in the photo.
Positions are image coordinates only; the app turns them into bearings and ESTIMATED coordinates with its own
measured geometry. Nothing the model says is treated as a measurement.
"""
import argparse, base64, io, json, os, re, sys, tempfile, zipfile, zlib, datetime

SCHEMA = "fieldsurvey-ai/1"
PHOTO_RE = re.compile(r"^(\d{8}_\d{6}(?:_\d{2,})?)\.jpg$")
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
    """Upright, downscaled copy WITHOUT any EXIF (no GPS tags): PIL writes no EXIF unless exif= is passed; verified below."""
    from PIL import Image, ImageOps
    im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
    im.thumbnail((MAX_SIDE, MAX_SIDE))
    buf = io.BytesIO(); im.save(buf, "JPEG", quality=85)
    data = buf.getvalue()
    if len(Image.open(io.BytesIO(data)).getexif()) != 0: raise RuntimeError("upload copy still has EXIF")
    return data, im.size


def meta_text(rec, transcript, location=True, notes=True):
    o, l, u, cam = rec.get("orientation", {}), rec.get("location", {}), rec.get("user", {}), rec.get("camera", {})
    lines = [f"time: {rec.get('time', {}).get('local_iso')}"]
    if location:
        lines.append(f"position: {l.get('latitude')}, {l.get('longitude')} (accuracy {l.get('horizontal_accuracy_m')} m), altitude MSL {l.get('altitude_msl_m')} m")
    lines += [
        f"camera true bearing: {o.get('true_bearing_corrected_deg')} deg, elevation angle: {o.get('elevation_corrected_deg')} deg, roll: {o.get('roll_corrected_deg')} deg",
        f"field of view: {cam.get('horizontal_fov_deg')} x {cam.get('vertical_fov_deg')} deg, zoom {cam.get('zoom_ratio')}",
    ]
    if notes:
        lines += [f"title: {u.get('title')}", f"notes: {u.get('notes')}", f"field tags: {', '.join(u.get('tags') or [])}"]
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
    try:
        return json.loads(text.strip())
    except ValueError:
        pass
    m = re.search(r"\{.*\}", text, re.S)
    if not m: raise ValueError("no JSON object in the reply")
    return json.loads(m.group(0))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("source", help="export .zip or folder")
    ap.add_argument("-o", "--out", default="ai_results", help="output folder")
    ap.add_argument("--model", default=os.environ.get("FSC_MODEL", "claude-sonnet-5-5"), help="Claude model id")
    ap.add_argument("--dry-run", action="store_true", help="show what would be sent; no API call, no transcription")
    ap.add_argument("--dry-run-transcribe", action="store_true", help="with --dry-run: do run local transcription")
    ap.add_argument("--no-voice", "--no-transcript", dest="no_voice", action="store_true", help="do not transcribe or send voice notes")
    ap.add_argument("--no-location", action="store_true", help="do not send coordinates/altitude")
    ap.add_argument("--no-notes", action="store_true", help="do not send title, notes or field tags")
    ap.add_argument("--skip-existing", action="store_true", help="skip photos that already have a result in the output folder")
    ap.add_argument("-y", "--yes", action="store_true", help="do not ask for confirmation before uploading")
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


def sanitize_tag(t):
    if not isinstance(t, str): return None
    t = re.sub(r"\s+", " ", "".join(ch for ch in t if ch.isprintable() and ch != ";")).strip().lower()[:32].strip()
    return t or None


def confidence(v):
    try:
        f = float(v)
    except (TypeError, ValueError):
        return None
    return f if 0.0 <= f <= 1.0 else None


def write_atomic(path, obj):
    tmp = path + ".part"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False); f.flush(); os.fsync(f.fileno())
    os.replace(tmp, path)


def embedded_record(jpg):
    """The record the app stores inside each exported JPEG (APP9 segments), or None."""
    sig = b"FieldSurveyRecord\0"
    parts, count, crc = {}, 0, 0
    with open(jpg, "rb") as f:
        if f.read(2) != b"\xff\xd8": return None
        while True:
            head = f.read(4)
            if len(head) < 4 or head[0] != 0xFF or head[1] in (0xD9, 0xDA): break
            data = f.read(int.from_bytes(head[2:], "big") - 2)
            if head[1] != 0xE9 or not data.startswith(sig): continue
            h = data[len(sig):len(sig) + 9]
            if len(h) < 9 or h[0] != 1: return None
            index, count, crc = int.from_bytes(h[1:3], "big"), int.from_bytes(h[3:5], "big"), int.from_bytes(h[5:], "big")
            parts[index] = data[len(sig) + 9:]
    if not count or any(i not in parts for i in range(count)): return None
    raw = b"".join(parts[i] for i in range(count))
    if zlib.crc32(raw) != crc: return None
    try:
        return json.loads(raw.decode("utf-8"))
    except ValueError:
        return None


def run(a, work, client=None, confirm=input):
    items = []
    for name in sorted(os.listdir(work)):
        m = PHOTO_RE.match(name)
        if not m: continue
        base = m.group(1); jpg = os.path.join(work, name); side = os.path.join(work, base + ".json")
        if os.path.exists(side):
            with open(side, encoding="utf-8") as f: rec = json.load(f)
        else:
            rec = embedded_record(jpg)
            if rec is None:
                print(f"{base}: no survey record in the photo or beside it, skipped"); continue
        if not rec.get("capture_id"):
            print(f"{base}: record has no capture_id, skipped (the app could not match the result)"); continue
        if a.skip_existing and os.path.exists(os.path.join(a.out, base + "_AI.json")):
            print(f"{base}: result exists, skipped"); continue
        items.append((base, jpg, rec, os.path.join(work, base + "_VOICE.m4a")))
    if not items:
        print("Nothing to do."); return []

    voices = sum(1 for it in items if os.path.exists(it[3]))
    print(f"{len(items)} photo(s) to analyse with model {a.model}.")
    print(f"  sending: upright image, longest side {MAX_SIDE} px, EXIF removed")
    print(f"  coordinates/altitude: {'NO' if a.no_location else 'YES'};  title/notes/tags: {'NO' if a.no_notes else 'YES'};  "
          f"voice transcripts: {'NO' if a.no_voice else f'YES ({voices} note(s), transcribed locally)'}")
    if a.dry_run:
        print("  DRY RUN: nothing is uploaded" + ("" if a.dry_run_transcribe else ", nothing is transcribed"))
    elif not a.yes:
        if confirm("Upload these to the Claude API? [y/N] ").strip().lower() not in ("y", "yes"):
            print("Cancelled; nothing was sent."); return []

    if client is None and not a.dry_run:
        try:
            import anthropic
        except ImportError:
            sys.exit("pip install anthropic pillow")
        if not os.environ.get("ANTHROPIC_API_KEY"): sys.exit("Set ANTHROPIC_API_KEY first.")
        client = anthropic.Anthropic()

    done = []
    for base, jpg, rec, voice in items:
        has_voice = os.path.exists(voice) and not a.no_voice
        if has_voice and a.dry_run and not a.dry_run_transcribe:
            transcript = None; print(f"{base}: voice note present; would be transcribed locally")
        else:
            transcript = transcribe(voice) if has_voice else None
        prompt = PROMPT.format(meta=meta_text(rec, transcript, location=not a.no_location, notes=not a.no_notes))
        data, size = upright_jpeg(jpg)
        print(f"{base}: {'(dry run) would send' if a.dry_run else 'sending'} {size[0]}x{size[1]} px, {len(data) // 1024} KB" + (" + transcript" if transcript else ""))
        if a.dry_run: print(prompt); continue
        img = base64.standard_b64encode(data).decode()
        try:
            msg = client.messages.create(model=a.model, max_tokens=1500, messages=[{"role": "user", "content": [
                {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": img}},
                {"type": "text", "text": prompt}]}])
            reply = "".join(b.text for b in msg.content if getattr(b, "type", "") == "text")
            r = parse_reply(reply)
            if not isinstance(r, dict): raise ValueError("reply is not a JSON object")
        except Exception as e:
            print(f"  failed: {e}", file=sys.stderr); continue
        objects = []
        for ob in (r.get("objects") or [])[:50]:
            try:
                x, y = float(ob["x"]), float(ob["y"])
                if 0 <= x <= 1 and 0 <= y <= 1:
                    objects.append({"label": str(ob.get("label", "object"))[:80], "u": round(2 * x - 1, 4), "v": round(1 - 2 * y, 4),
                                    "confidence": confidence(ob.get("confidence"))})
            except (KeyError, TypeError, ValueError, AttributeError): pass
        raw_tags = r.get("tags") if isinstance(r.get("tags"), list) else []
        tags = [t for t in dict.fromkeys(sanitize_tag(t) for t in raw_tags) if t][:8]
        txt = lambda v, n: v[:n] if isinstance(v, str) else None
        out = {"schema": SCHEMA, "capture_id": rec.get("capture_id"), "model": a.model,
               "created_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
               "description": txt(r.get("description"), 2000), "tags": tags, "objects": objects,
               "notes": txt(r.get("notes"), 2000), "voice_transcript": transcript}
        path = os.path.join(a.out, base + "_AI.json")
        write_atomic(path, out)
        done.append(path); print(f"  {len(objects)} objects, tags: {', '.join(tags)}")

    if done:
        zp = os.path.join(a.out, "ai_results.zip")
        with zipfile.ZipFile(zp, "w") as z:
            for p in done: z.write(p, os.path.basename(p))
        print(f"\nWrote {len(done)} result(s). Import {zp} in the app: Gallery > ⋮ > Import AI results.")
    return done


if __name__ == "__main__":
    main()
