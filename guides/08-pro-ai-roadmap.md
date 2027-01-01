# Pro / Online AI Roadmap Notes (Future)

Architecture notes for optional online AI features if SingComfy adds a Pro tier later. Kept out of the current 100% offline/local-first build.

## 1. Cloud AI Vocal Separation (Mel-Band RoFormer)

- **Why online instead of only on-device:** Most Burmese Android users run mid-range phones (Snapdragon 6xx / MediaTek Helio & Dimensity) where on-device neural separation takes 45-90s and heats up the device.
- **Model:** `Mel-Band RoFormer` (2-stem vocal/instrumental, current SOTA for dense pop/rock and heavy ballad reverb).
- **Hosting:** Serverless GPU (Modal, RunPod, or Replicate) on L4/T4/A10G.
  - **Speed:** ~3-6 seconds for a 4-minute song regardless of user hardware.
  - **Estimated cost:** ~$0.002 to $0.005 per song.
  - **App size impact:** 0 MB (no bundled models or ONNX runtime needed for cloud mode).
- **Storage & privacy:**
  - Treat server jobs as ephemeral per-user processing (delete uploaded audio & outputs on the server right after download; never redistribute copyrighted audio publicly).
  - Save the downloaded instrumental **persistently on the user's device** encoded as AAC/Opus (~3-5 MB per song) so each song is only ever processed once.
  - Pair the saved instrumental with the original track to turn the Vocal Remover slider into a smooth 0-100% guide-vocal fader (compensating for AAC priming delay).
- **Google Play compliance:** Processing a user's own local audio file on a backend (same model as Moises / Lalal.ai / BandLab) is Play-safe. Never add a YouTube downloader/extractor to the `play` flavor (instant policy violation under Device and Network Abuse).

## 2. Burmese Synced Lyrics (Gemini Flash + Paste-to-Sync)

- **Why not Whisper or standard lyric APIs for Burmese:**
  - Online lyrics APIs like `LRCLIB` were removed from the Android app because they were sparse for Burmese and added third-party licensing risk.
  - `Musixmatch` free tier truncates at 30% and commercial licensing is expensive.
  - `Whisper` (`tiny`/`base`/`small`) performs poorly on Burmese speech and fails badly on Burmese singing.
- **Two-stage online pipeline for Burmese (`မြန်မာဘာသာ`):**
  1. Run vocal separation first to get a clean vocal stem (compress to mono 16 kHz Opus, ~400 KB).
  2. Send the isolated vocal stem to **Gemini Flash** (multimodal audio) to output timestamped `.lrc` lines (~$0.003 to $0.01 per 4-minute song).
  3. **High-accuracy mode ("Paste Lyrics -> Auto-Sync"):** Let users paste plain-text Burmese lyrics (easy to find on Facebook/lyric sites) and ask Gemini Flash / forced alignment to only produce timestamps against the vocal stem (~95%+ accuracy since words are not guessed).
  4. Provide a simple `+/- 0.5s` lyric sync nudge in the player and save the resulting `.lrc` persistently alongside the track.

## 3. Combined Pro Economics

- **Total cloud cost per song (RoFormer + Gemini Flash):** ~$0.005 to $0.015 (~65-200 songs per $1).
- **Fallback order:** Local `.lrc` / embedded tags / pasted lyrics -> future AI stem + Burmese lyrics generation (cached permanently on device).
