# Play Console preparation

Owner checklist, reviewed December 31, 2026. No account setting, tester membership, track, listing, video or upload was changed. Start with the [release gates](../07-play-store.md).

## Account and availability

- Complete the Console's [identity requirements](https://support.google.com/googleplay/android-developer/answer/10841920?hl=en) for the actual account type. New personal accounts can also require [verification on a real, non-rooted Android 10 or later phone](https://support.google.com/googleplay/android-developer/answer/14316361?hl=en). The account owner does this in the Play Console mobile app. Keep the public support email monitored and confirm the developer display name and contact information.
- Choose an app, free distribution, English as the initial listing language and Burmese as the additional listing. [Select Myanmar](https://support.google.com/googleplay/android-developer/answer/7550024?hl=en) in the production country selector and check each test track separately. Country targeting uses the tester's Play country. Confirm the current picker and real device availability. A developer registration country list alone does not prove user distribution eligibility.
- Per [Google's trader status guidance](https://support.google.com/googleplay/android-developer/answer/17594752?hl=en), active accounts have a declaration deadline of **February 1, 2027**. Check **Manage account → Account details → About you**. Google permits non-trader status when the account distributes no apps in the EEA or UK. Check the entire portfolio, territories, business activity, legal status and revenue arrangements before changing an existing answer. If the field is locked, the owner should use Console support. Do not create a substitute developer account.
- A trader account must also confirm the app status under **Monitor and improve → Policy and programs → App content**. Follow certification and per-app terms URL prompts. Personal-account traders should anticipate public phone and address details. Non-trader declarations have consumer protection implications. Disabling ads or donations in this app does not decide the account status or resolve media rights. A false declaration risks removal. Get legal advice if unsure.
- Follow the [signing and upgrade plan](signing.md) before any upload. Review package registration, agreements and distribution countries. Upload only the approved, production-signed Play bundle.

## App content answers to review

[Google's review instructions](https://support.google.com/googleplay/android-developer/answer/9859455?hl=en) govern the Console declarations. Revisit new or conditional questions shown for this account.

| Topic | Recommended answer or action |
| --- | --- |
| Category, tags and listing | Music and Audio. Use [the English and Burmese drafts and graphic checklist](listings.md). |
| App access | All app functionality available without a SingComfy account, payment, special hardware key or invitation. Ordinary microphone, optional camera and file permissions are explained in context. Check that an unauthenticated reviewer can reach every feature. If a required third-party login or region gate appears, disclose it and give a valid review path. Never submit a personal account password. |
| Ads and Advertising ID | The Play flavor sells nothing and integrates no app ad SDK, house banners or Advertising ID client. Select **No** for the app's own ad implementation and Advertising ID use if the release package confirms it. The Sing tab opens third-party pages that can display ads. Verify treatment of actual embedded ad placements with Play before certifying the broad “Contains ads” answer. If an in-scope placement exists, declare it even when the publisher earns nothing. Avoid a blanket ad-free promise about websites. |
| Audience | Recommend adults 18+ if adults are the actual intended audience. The open browser, third-party content and camera sharing are significant. Review store art and copy, including the mascot, for unintended child targeting. If younger users are actually targeted, re-evaluate all appropriate age groups and [Families obligations](https://support.google.com/googleplay/android-developer/answer/9867159?hl=en) before launch. An age choice is separate from the assigned content rating. |
| Content rating | Complete the [IARC questionnaire](https://support.google.com/googleplay/android-developer/answer/9859655?hl=en) for a music app. Disclose unrestricted web access, streaming, external content, possible explicit lyrics or video, local recording and outgoing Android sharing where asked. There is no SingComfy social feed, chat, public upload service, gambling or in-app purchase. Read the exact user-interaction question in light of third-party sites. Do not preselect a rating or rely only on a clean demo. |
| Data safety and privacy | Use the [flow-by-flow worksheet](data-safety.md). Close its external service and WebView questions first. Confirm app name, privacy contact, handling, retention and deletion on the actual public policy and in About. |
| Permissions | Explain foreground microphone preview, optional camera, local audio library, individual media picker and export notifications. The Play artifact should have no broad photo/video, accessibility, overlay, package installer, screen projection or background microphone/camera service. Check [the sensitive permissions rules](https://support.google.com/googleplay/android-developer/answer/16558241?hl=en) if a new declaration appears. |
| Other questionnaires | Answer from the shipped app. It offers no financial service, health tracking, government service or news publication. It applies local audio separation and camera effects. Describe those operations exactly if asked about AI or manipulated media. No prompt-based content generation was identified. |
| Rights | Explain digital backing, video capture, processing, recording, mixing and MP4 sharing truthfully. Supply evidence for each authorized source, lyrics and model. An owner's demo license for one track does not authorize the rest of the product. See [the research and product choices](youtube-rights.md). |

### Review access instructions

> Open SingComfy. In Library choose Open and select a local audio or video file you have permission to use. No library scan or sign-in is required. Play the file and adjust key, tempo and vocal level. Choose Record, then Mic only or Mic and camera. Allow microphone access for preview. Start and stop a short take, adjust the mix and tap Save. Find the MP4 under Songbook → Recordings or Movies/SingComfy. For web playback, open Sing and enter an authorized HTTPS test page. Supported pages can supply backing audio and video for the recorder. Online lyrics search and the optional model download each ask for confirmation.

Supply a reachable owner-controlled, rights-cleared test page and media before sending. Disclose all supported sources, including YouTube. Keep permissions and network behavior the same as for normal users. Make any required demo content accessible from reviewer locations. No fabricated credentials or example URLs belong in the submission.

## Foreground services and demonstration videos

The [manifest permissions](../../app/src/main/AndroidManifest.xml#L11) and [services](../../app/src/main/AndroidManifest.xml#L66) cover three types across OS versions. [Google's form](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en) asks for the feature, impact of delay or interruption and a video link demonstrating the initiating steps for each type. Match the live choices. Use the [Android service types](https://developer.android.com/develop/background-work/services/fgs/service-types) to distinguish the older export path. If a type lacks a dedicated Console choice, provide the accurate description in the available explanation and seek clarification where needed.

### mediaPlayback

**Declaration draft**. A user chooses a track or direct media stream in Library and starts playback. The [media session service](../../app/src/main/java/com/singcomfy/app/player/PlaybackService.kt#L59) lets the singer continue listening with the screen off or while viewing other material. Delaying playback breaks the Play control. Interrupting it stops the song mid-practice. The user can pause or stop playback through the player or system transport controls. This declaration does not cover background website playback.

**Demo**. Show Android version, app build, Library → Open, an original local file and the Play action. Press Home, open the notification shade and show continuing progress. Pause using the media control. Return to the app and show the paused position. In a separate shot show that a playing web page pauses on leaving the app.

### mediaProcessing on Android 15 and later

**Declaration draft**. After recording, the user taps [Save](../../app/src/main/java/com/singcomfy/app/recorder/RecorderOverlay.kt#L2201). SingComfy [starts a foreground export](../../app/src/main/java/com/singcomfy/app/recorder/RecordingExportService.kt#L107) to render, encode, mix and publish the requested MP4 locally. The singer can leave the screen during processing. A delay prevents immediate review or sharing. An interrupted export can lose unsaved work because the queue is held in memory. The notification shows progress and offers cancellation of the active save. The service stops after the queue finishes.

**Demo**. On API 35 or 36, show a short original performance, stop capture, change a mix value and tap Save. Allow notifications for the demonstration. Press Home, show the progress notification, return through the notification, then play the saved entry in Songbook. In a separate disposable take show **Cancel this save** and confirm no partial gallery item appears. Show that the mic and camera are no longer capturing during export.

### dataSync through Android 14

**Declaration draft**. Select **Local processing → Import or export** when offered. The same user-initiated local MP4 save runs under [the legacy service type](../../app/src/main/java/com/singcomfy/app/recorder/RecordingExportService.kt#L117) through API 34. Android 15 introduced mediaProcessing. The manifest caps the dataSync permission at 34. This service transfers no recordings to a server. Delay or interruption has the same effect on the unsaved take. It does not drive model downloads, update checks or periodic synchronization.

**Demo**. On Android 14 show Settings with the OS version, then the review screen, Save, progress in the background and the completed local movie. Include an offline run with a local file. Demonstrate cancel on a second disposable take. A clip from Android 16 alone cannot demonstrate this path.

### Capture checklist

- [ ] Record each path in the actual Play build on the stated Android version. Use original media, clean test accounts or no accounts, an authorized performer and no personal notifications, unlicensed audio or browser history. Use a second camera if a system screen recorder would contend for the microphone.
- [ ] Show the initiating tap, ongoing notification, user control, result and service termination. Avoid jump cuts that obscure the trigger. Add brief English narration or captions identifying the feature and the effect of interruption. Verify audio, legibility and access without a login before submitting links.
- [ ] Check denied notification permission separately. Android 13+ [can show the service in Active apps](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping) even when the shade omits the notification. System Stop terminates the whole app and can lose other queued saves. [Media-session exemptions](https://developer.android.com/develop/ui/views/notifications/notification-permission) differ from export notifications.
- [ ] Test queue completion, cancel during render and disk copy, disk-full errors and [Android time limits](https://developer.android.com/develop/background-work/services/fgs/timeout). Background media processing on affected releases has a cumulative six-hour allowance per 24 hours. [Timeout handling](../../app/src/main/java/com/singcomfy/app/recorder/RecordingExportService.kt#L193) cancels processing and stops the service. Do not promise work survives a process kill.
- [ ] Owner supplies separate accessible evidence links for mediaPlayback, mediaProcessing and legacy dataSync. These are review demonstrations, separate from optional promotional media.
