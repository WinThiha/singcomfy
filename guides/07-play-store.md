# 7. SingComfy Android Play readiness

**Hold submission.** The Android preparation branch is for testing. The integrated app still records web backing audio and video. The rights to capture, mix, export and share that material remain unresolved. Separate decisions are needed for the instrumental model, online lyrics and data disclosures. Free distribution and non-trader status do not remove those obligations.

Reviewed December 31, 2026. Scope starts at Android integration commit `033080b`. The owner retains control of product choices, testing, signing, account settings, production merging and publication.

## Decisions before any external test

1. **Web sources.** Decide which sites and materials have documented permission for real-time effects, digital backing and video capture, mixing, MP4 export and sharing. The recommended first partner pilot uses original masters from Myanmar creators with the necessary rights. Review synchronized replay separately. [Rights analysis and competitor evidence](play/youtube-rights.md).
2. **Model and lyrics.** Establish permission for the exact UVR-MDX-NET Inst HQ 3 weights and lyric display, caching and other uses. If either cannot be established, decide on a licensed replacement or revised scope. [Source files, checksums and unresolved grants](play/models-and-lyrics.md).
3. **Privacy.** Resolve provider retention and sharing, default WebView traffic, embedded ads and system crash reports. Provide a private support contact, approve the [policy draft](../docs/privacy.html) and have the owner publish it at [the in-app URL](https://singcomfy.winthiha.com/privacy.html) before submission. [Data safety worksheet](play/data-safety.md).
4. **Account and signing.** Confirm the audience, trader status across all apps, Myanmar country targeting and signing custody. Keep the production package ID and the existing GitHub app-signing certificate if feasible. The published 1.7.2 APK already uses code 13. Allocate a higher unused code before the first Play release. [Signing plan and public fingerprint](play/signing.md).

## What ships in the Android flavors

| Capability | Play | GitHub |
| --- | --- | --- |
| Sing browser, real-time effects, local media and Songbook | Yes | Yes |
| Recorder, microphone preview, optional camera, effects, Studio Mixer, web backing and MP4 | Yes | Yes |
| Local model-assisted separation after an optional download and optional lyrics search | Yes | Yes |
| Audio library scanning with permission and individual file selection | Yes | Yes |
| Broad video library permission and direct APK updater | No | Available |
| Live FX, accessibility interception, overlays and screen projection | Removed | Removed |
| In-app donation prompts or app ad placements | None intended | None intended |

Third-party sites can show advertising and use cookies. See [the integrated audit](play/audit.md) and [artifact verification](play/verification.md) for the exact scope and evidence. The [MediaPipe build guide](play/mediapipe.md) explains the source-built dependency and the limits of the telemetry checks.

## Owner release sequence

- [ ] Clear the four decisions above and run the [device and upgrade checks](play/testing.md). Keep the current phone build separate. A local debug-signed bundle is unsuitable for Play.
- [ ] Prepare the approved Play release with a new version and the correct upload identity, then validate the signed bundle, final permissions, 16 KB compatibility and Play-delivered APK certificate.
- [ ] Enter [the English and Burmese listings](play/listings.md). Supply genuine screenshots, the approved icon, feature graphic, contact details and authorized demo material.
- [ ] Complete [Console declarations and demonstration videos](play/console.md), including mediaPlayback, mediaProcessing and the older dataSync path. Confirm that reviewer instructions describe all actual features. Recheck the [Data safety answers](play/data-safety.md) and the live policy.
- [ ] Use an approved test track. If the personal-account requirement applies, keep at least 12 testers continuously opted into closed testing for 14 days and document real use, fixes and retests. [Testing and production access](play/testing.md).
- [ ] Review the production access outcome, remaining policy warnings, supported devices and country availability. Start the Myanmar rollout only with explicit owner approval.

No store decision can be predicted from a competitor's availability, a compilation result or a single successful phone test. Recheck the [target API deadline](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en-en) and [Play review requirements](https://support.google.com/googleplay/android-developer/answer/9859455?hl=en) when submitting.
