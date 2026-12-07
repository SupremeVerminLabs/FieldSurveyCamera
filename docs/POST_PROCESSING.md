# Post-processing on a PC (optional)

The phone stays offline. AI analysis runs on a PC from an export:

1. In the app: Gallery › long-press to select photos › Share/Save **ZIP bundle** (includes photos, records, voice notes).
2. On the PC: `pip install anthropic pillow` (optional: `pip install openai-whisper` plus ffmpeg, for local voice-note transcription).
3. `export ANTHROPIC_API_KEY=...` (Windows: `set ANTHROPIC_API_KEY=...`). Never put the key in a file in the repo.
4. `python tools/analyze_export.py FieldSurvey_YYYYMMDD_HHMMSS.zip -o results/`
   - Before uploading, the script lists how many photos and exactly what will be sent, and asks for confirmation (`--yes` skips the question).
   - `--no-location` (no coordinates/altitude), `--no-notes` (no title/notes/tags), `--no-transcript` (no voice notes).
   - `--dry-run` shows the prompts and image sizes; it uploads nothing and transcribes nothing (`--dry-run-transcribe` to test Whisper).
   - `--skip-existing` avoids paying again for photos that already have a result; `--model <id>` picks the model (default `claude-sonnet-5-5`).
   - Temporary files are always removed; the uploaded image copy has no EXIF (no GPS tags inside the image).
5. Copy `results/ai_results.zip` to the phone and use Gallery › ⋮ › **Import AI results**.

What is sent: an upright copy of each photo (longest side 1568 px) and its recorded metadata (time, position, bearing, elevation, roll,
field of view, title, notes, tags, voice transcript). Each call costs API usage.

What comes back: a description, suggested tags, the model's notes and the image positions of notable objects, stored as `<base>_AI.json`
next to the photo (imports are size-limited, validated and written atomically). The record is not changed by importing. You can adopt a
suggested tag yourself, one tap per tag; it then becomes an ordinary field tag of the photo. In the photo's detail screen, **Locate** turns an object's image position into a bearing/elevation with the app's own
measured geometry, and from there into an ESTIMATED coordinate with the chosen method.

Not verified in this session: a live API call (no key here). The request format is the standard Messages API image block; check
https://docs.claude.com if the call fails.
