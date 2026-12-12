"""Offline tests for analyze_export.py with a stub client (never calls the real API). Run: python -m unittest tools/test_analyze_export.py"""
import argparse, io, json, os, struct, sys, tempfile, unittest, zipfile, zlib
sys.path.insert(0, os.path.dirname(__file__))
import analyze_export as ax
from PIL import Image


class Block:
    type = "text"
    def __init__(self, t): self.text = t


class StubClient:
    def __init__(self, reply): self.reply = reply; self.calls = []; self.messages = self
    def create(self, **kw): self.calls.append(kw); return type("M", (), {"content": [Block(self.reply)]})()


def args(out, **kw):
    d = dict(out=out, model="stub", dry_run=False, dry_run_transcribe=False, no_voice=False, no_location=False, no_notes=False, skip_existing=False, yes=True)
    d.update(kw); return argparse.Namespace(**d)


class AnalyzeExportTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.work = os.path.join(self.tmp.name, "in"); self.out = os.path.join(self.tmp.name, "out")
        os.makedirs(self.work); os.makedirs(self.out)
        im = Image.new("RGB", (4000, 3000), (90, 120, 80))
        exif = Image.Exif(); exif[0x0112] = 1; exif[0x010F] = "TestMaker"
        im.save(os.path.join(self.work, "20261207_101500.jpg"), exif=exif.tobytes())
        rec = {"capture_id": "abc", "time": {"local_iso": "t"}, "location": {"latitude": 38.123456, "longitude": -120.654321},
               "orientation": {}, "camera": {}, "user": {"title": "Secret mine", "notes": "private note", "tags": ["shaft"]}}
        json.dump(rec, open(os.path.join(self.work, "20261207_101500.json"), "w"))

    def tearDown(self): self.tmp.cleanup()

    def embed_record(self):
        """Puts the sidecar inside the JPEG the way the app does, then removes the .json file."""
        jpg = os.path.join(self.work, "20261207_101500.jpg"); side = os.path.join(self.work, "20261207_101500.json")
        record = open(side, "rb").read(); photo = open(jpg, "rb").read()
        data = b"FieldSurveyRecord\0" + struct.pack(">BHHI", 1, 0, 1, zlib.crc32(record)) + record
        open(jpg, "wb").write(photo[:2] + b"\xff\xe9" + struct.pack(">H", len(data) + 2) + data + photo[2:])
        os.remove(side)

    def test_record_inside_the_photo_is_used_when_there_is_no_json_file(self):
        self.embed_record()
        c = StubClient("{}")
        self.assertEqual(1, len(ax.run(args(self.out), self.work, client=c)))
        self.assertIn("38.123456", c.calls[0]["messages"][0]["content"][1]["text"])

    def test_output_is_sanitised_and_written(self):
        reply = json.dumps({"description": "d", "tags": ["Metal Roof", "a;b", 7, "metal roof"], "notes": "check",
                            "objects": [{"label": "x", "x": 0.75, "y": 0.25, "confidence": 5}, {"label": "out", "x": 2, "y": 0}]})
        c = StubClient(reply)
        done = ax.run(args(self.out), self.work, client=c)
        self.assertEqual(1, len(done)); self.assertEqual(1, len(c.calls))
        r = json.load(open(done[0]))
        self.assertEqual(["metal roof", "ab"], r["tags"])
        self.assertEqual([{"label": "x", "u": 0.5, "v": 0.5, "confidence": None}], r["objects"])
        self.assertEqual("check", r["notes"])
        self.assertFalse(any(f.endswith(".part") for f in os.listdir(self.out)))
        self.assertTrue(os.path.exists(os.path.join(self.out, "ai_results.zip")))

    def test_upload_has_no_exif_and_is_downscaled(self):
        data, size = ax.upright_jpeg(os.path.join(self.work, "20261207_101500.jpg"))
        self.assertEqual(0, len(Image.open(io.BytesIO(data)).getexif()))
        self.assertEqual(ax.MAX_SIDE, max(size))

    def test_privacy_flags_remove_location_and_notes_from_prompt(self):
        c = StubClient("{}")
        ax.run(args(self.out, no_location=True, no_notes=True), self.work, client=c)
        prompt = c.calls[0]["messages"][0]["content"][1]["text"]
        self.assertNotIn("38.123456", prompt); self.assertNotIn("Secret mine", prompt); self.assertNotIn("private note", prompt)
        c2 = StubClient("{}"); ax.run(args(self.out), self.work, client=c2)
        self.assertIn("38.123456", c2.calls[0]["messages"][0]["content"][1]["text"])

    def test_declined_confirmation_sends_nothing(self):
        c = StubClient("{}")
        self.assertEqual([], ax.run(args(self.out, yes=False), self.work, client=c, confirm=lambda _: "n"))
        self.assertEqual([], c.calls)

    def test_dry_run_calls_nothing_and_does_not_transcribe(self):
        open(os.path.join(self.work, "20261207_101500_VOICE.m4a"), "wb").write(b"x")
        called = []
        orig = ax.transcribe; ax.transcribe = lambda p: called.append(p) or "t"
        try:
            c = StubClient("{}")
            ax.run(args(self.out, dry_run=True), self.work, client=c)
            self.assertEqual([], c.calls); self.assertEqual([], called)
        finally:
            ax.transcribe = orig

    def test_skip_existing_and_missing_capture_id(self):
        json.dump({"x": 1}, open(os.path.join(self.out, "20261207_101500_AI.json"), "w"))
        c = StubClient("{}")
        self.assertEqual([], ax.run(args(self.out, skip_existing=True), self.work, client=c)); self.assertEqual([], c.calls)
        rec = json.load(open(os.path.join(self.work, "20261207_101500.json"))); rec["capture_id"] = None
        json.dump(rec, open(os.path.join(self.work, "20261207_101500.json"), "w"))
        self.assertEqual([], ax.run(args(self.out), self.work, client=c)); self.assertEqual([], c.calls)

    def test_parse_reply_prefers_whole_json(self):
        self.assertEqual({"a": 1}, ax.parse_reply('{"a": 1}'))
        self.assertEqual({"a": 1}, ax.parse_reply('Here: {"a": 1} done'))


if __name__ == "__main__":
    unittest.main()
