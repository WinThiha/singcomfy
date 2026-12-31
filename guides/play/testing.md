# Closed test and production access

Use after the [rights and privacy gates](../07-play-store.md) are resolved and the owner approves testing. Keep the currently installed personal test build separate from every rehearsal below.

## Who needs the closed test

[Google's personal-account rules](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en) apply to personal accounts created after November 13, 2023. Check the actual Dashboard. At application time at least **12 people must each have been continuously opted into the closed test for the preceding 14 days**. An invitation, sideloaded APK or internal-track install does not count. A replacement starts their own clock. Do not promise access on day 14. Google reviews engagement, test findings and readiness and may request additional testing.

## Owner preparation

- [ ] Set up the app, closed track, test countries, real support contact and private feedback channel. Check the [testing setup guide](https://support.google.com/googleplay/android-developer/answer/9845334?hl=en). Choose an email list or Google Group. Testers need eligible Google accounts. Check Play country and device compatibility. Internal testers must leave the internal test before joining closed testing.
- [ ] Recruit actual karaoke users. A suggested buffer is 16 to 20 willing participants so absences do not immediately jeopardize the threshold. Include Myanmar readers, older and lower-memory phones, several Android versions, speakers, wired and Bluetooth headsets, and people who prefer recording without a camera. Do not buy opt-ins, require reviews or recruit anyone to manufacture activity.
- [ ] Explain the time commitment, optional permissions, browser activity and data use. Give testers rights-cleared original media and an authorized HTTPS test site. No accounts, real lyrics, home videos, sensitive files or third-party song downloads should be required. Testers can keep their recordings private.
- [ ] After the approved release is available, supply the actual opt-in and listing links privately. Confirm each participant joined the closed track with the intended Play account and installed its version. Track the Console count, sign-up date, build, device class and checks completed with minimal personal information. Keep addresses and raw feedback outside the repository.
- [ ] Prepare a clean-install device and a separate upgrade device. Rehearse [certificate continuity and data preservation](signing.md) before inviting existing GitHub users. Never tell them to uninstall a working app to fix a signing mismatch.

## Suggested two-week exercise plan

Track eligibility from actual opt-in, independent of this schedule. This is a suggested spread of sessions, with time for fixes and retesting.

| When | What to exercise | Evidence to record |
| --- | --- | --- |
| Days 1–2 | Install and launch, default web requests, English and Burmese listing accuracy, Library scan denial, Open, local audio/video and Songbook | App version, OS, first-run problems, permissions requested, ability to continue after denial |
| Days 3–4 | Key, tempo, EQ, vocal level, A–B loop, authorized web playback, direct HTTPS streams, links shared into Sing, app switch, lock and interruption | Any audio leakage after leaving the web tab, audible artifacts, resume behavior and timing |
| Days 5–6 | Microphone denial and retry, mic only, camera denial, preview and headphones, incoming call, screen lock, competing recorder, privacy toggles | Mic and camera indicators, monitor feedback, interrupted take handling, no hidden recording |
| Days 7–8 | Front and rear cameras, effects, segmentation, clap alignment, lighting changes, orientation, route changes and speaker/headphone profiles | Preview quality, dropped frames, sync, heat, unsupported hardware and CPU fallback |
| Days 9–10 | Studio Mixer and presets, alternate layouts and aspect ratios, slow storage, notification denied, save while backgrounded, cancel one of two saves and share a synthetic clip | Partial gallery files, action on wrong take, exported A/V sync, deletion consent, playback from Movies |
| Days 11–12 | Optional model consent and refusal, lost connection, low space, local separation offline, remove model and stem independently, import own lyrics, cancel online search and clear saved lyrics | Failed downloads recover cleanly, no lyric request before confirmation, meaningful errors and retained settings |
| Days 13–14 and later | Upgrade within the track, recheck previously reported failures, repeat longer sessions and compare representative low-end phones | Fixed build, reporter retest, open risks, continued opt-in and current Console eligibility |

Cover Android 10–12 shared storage, Android 13 notification choices, Android 14 legacy export and Android 15/16 media processing. Use real 4 KB and 16 KB devices or appropriate emulators. Separately check mobile data interruptions, codec support, slow processors and GPU fallback. Synthetic emulator successes cannot measure audio quality or physical sensor timing.

## Feedback and decision log

For each issue keep a pseudonymous tester ID, build code, phone/OS, route, language, steps, expected result, actual result, reproducibility, severity, fix reference and retest outcome. Ask which steps felt unclear and whether each permission made sense. Do not request private recordings, account names, browser histories or shared signed URLs. Ask for synthetic reproduction steps first. Limit access, redact diagnostics and remove tester contacts and raw reports when no longer needed under the owner's stated retention policy.

Stop release for unresolved capture after backgrounding, an unauthorized transfer, an unusable opt-out, lost recordings or private data, repeatable crashes, failed upgrades, integrity errors or unlicensed content. Re-test affected paths on the new build. Do not treat a passing build or twelve installations as proof of readiness.

## Production access application

Use **Dashboard → Apply for production** only once eligible. Fill these prompts with real evidence. Do not submit predictions about past engagement.

1. **Closed test.** State recruitment channels and difficulty, eligible participants, date range and builds. Describe which features people actually tried, differences from expected everyday use, feedback channels and specific themes. Include missing coverage and the action taken.
2. **App and users.** Describe the intended audience and why the app is useful, for example adult singers in Myanmar practicing difficult passages in a comfortable key and reviewing their own authorized performances. Select the first-year install range based on actual audience and reach. Do not invent a forecast or count GitHub downloads as Play testers.
3. **Production readiness.** Connect individual problems to specific fixes and retest results. Summarize permissions, export, performance, update and privacy checks, the rights evidence and any accepted residual risks. Explain what determined readiness. Keep notes available if Play requests a longer test.

Production access approval is separate from app review and permission to publish. Recheck the final bundle, data disclosures, screenshots, links, signing certificate, audience and Myanmar country selection before the owner starts any roll-out.
