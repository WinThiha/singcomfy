# 7. SingComfy Android Play readiness

**Owner decisions in progress (updated January 1, 2027).** The owner has chosen to keep YouTube recording and the optional `UVR-MDX-NET-Inst_HQ_3.onnx` download (accepting the associated review and licensing risks) and to remove LRCLIB online lyrics search in favor of local `.lrc`, embedded, imported and pasted lyrics. Remaining Phase A item: resolve the outstanding provider privacy and Data safety questions before finalizing the policy and store submission. Free distribution and non-trader status do not remove legal or policy obligations.

Reviewed December 31, 2026 and updated January 1, 2027. Scope starts at Android integration commit `033080b`. The owner retains control of product choices, testing, signing, account settings, production merging and publication.

## Owner decisions

1. **Web sources (decided: keep).** Retain YouTube browsing, live DSP, digital backing capture, karaoke video frame capture, camera/split-screen recording, Studio Mixer, and MP4 export/sharing as implemented, and attempt Google Play review with the full feature set. Owner accepts the policy and licensing risk; Google Play acceptance does not establish copyright permission. [Rights analysis and competitor evidence](play/youtube-rights.md).
2. **Model and lyrics (decided).** Keep the optional, user-initiated `UVR-MDX-NET-Inst_HQ_3.onnx` download as an accepted residual licensing risk while free and unbundled (revisit if monetizing, flagged in review, or contested). Remove LRCLIB online lyrics search; keep local `.lrc` sidecars, embedded tags, import, and paste, leaving room for future AI lyrics generation. [Source files, checksums and decisions](play/models-and-lyrics.md).
3. **Privacy.** Resolve provider retention and sharing, default WebView traffic, embedded ads and system crash reports. Provide a private support contact, approve the [policy draft](../docs/privacy.html) and have the owner publish it at [the in-app URL](https://singcomfy.winthiha.com/privacy.html) before submission. [Data safety worksheet](play/data-safety.md).
4. **Account and signing.** Confirm the audience, trader status across all apps, Myanmar country targeting and signing custody. Keep the production package ID and the existing GitHub app-signing certificate if feasible. The published 1.7.2 APK already uses code 13. Allocate a higher unused code before the first Play release. [Signing plan and public fingerprint](play/signing.md).

## What ships in the Android flavors

| Capability | Play | GitHub |
| --- | --- | --- |
| Sing browser, real-time effects, local media and Songbook | Yes | Yes |
| Recorder, microphone preview, optional camera, effects, Studio Mixer, web backing and MP4 | Yes | Yes |
| Local model-assisted separation after an optional download and local lyrics (.lrc / embedded / paste) | Yes | Yes |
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
