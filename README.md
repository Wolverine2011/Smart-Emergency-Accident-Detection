# Smart SOS Alert

Android application for sensor-based accident monitoring, emergency contacts, SOS alerts, and family trip updates. Requires Android 8.0 or later.

## Current changes

- Redesigned dashboard, profile, trip screen, SOS countdown, contact cards, and bottom navigation using a charcoal and mint palette, rounded surfaces, readable type, and animated transitions. Dashboard animations pause when hidden and respect the system animation setting.
- Four offline SOS sounds: siren, alarm, rescue, and pulse. Preview uses the existing alarm volume; actual SOS requests maximum alarm volume and restores it afterward, while respecting subsequent user volume adjustments and device policy.
- The SOS countdown belongs to the alert session rather than the screen. Closing or recreating the screen does not reset it. “I’m safe” cancels immediately before dispatch. Background crash detection posts an alert notification and requests a full-screen countdown when the OS permits it.
- At expiry, SOS requests a fresh GPS fix, submits texts to enabled emergency contacts, then requests a call to the first valid contact when automatic calling is enabled. If no fix arrives within approximately eight seconds, the text explicitly says GPS is unavailable. Carrier submission, failure, and missing confirmation are shown separately; recipient delivery is never assumed. History retains the result.
- New contacts default to +91. Local Indian mobile numbers are normalized and validated; explicit international country codes are retained. The two exact sample contacts seeded by the old app are removed once.
- Family trips show live location and GPS speed on this device, with chosen family contacts, 5/10/15 minute SMS updates, and an “I’m safe” check-in. Sustained overspeed needs ten seconds of reliable GPS samples. Bike and car messages differ, with a five-minute cooldown and a return below the threshold before another overspeed alert.
- SMS map links show the location at the time of the message. The family dashboard reads current trip data from the Vercel and Neon backend. See [Family API deployment](backend/README.md) for setup and migration instructions.
- Practice SOS and crash simulation do not send texts or make calls. Nearby location sharing no longer substitutes sample coordinates when GPS is unavailable.

## Use

1. Add your real contacts in Contacts. All enabled contacts receive emergency SOS; the first contact in the displayed order is the call target.
2. Save your profile, medical details, SOS sound, countdown, sensitivity, and automatic call setting.
3. Allow location, SMS, phone, and notification access. On supported devices, Profile → Lock-screen alert settings opens the system setting for full-screen alerts.
4. Start protection before driving. For family updates, choose recipients in Trips and enable sharing. End the trip using the switch or notification action.

Automatic crash alerts require several recent, reliable speed readings at or above 24 km/h, a sustained impact with a horizontal component, and two speed readings showing a sharp slowdown immediately afterward. The app estimates the vertical direction from gravity and checks for free fall before impact to filter out road bumps and handset drops. Sensitivity changes the required peak impact. This rule-based detector can miss low-speed crashes, collisions while stationary, and crashes during GPS outages. In Sensor Lab, replay a phone drop or vehicle impact through the detector using synthetic readings. Real-world crash sensitivity and false-alarm rates have not been measured.

SMS uses the device SIM and carrier plan. A working GPS signal, permissions, cellular coverage, and sufficient battery are needed. Speed alert settings are personal thresholds, not road speed-limit data. Unknown GPS speed is displayed as unavailable.

## Verification status — 15 October 2026

`python -X utf8 verify_source.py` passed: 45 XML files parse, referenced resources resolve, 79 checked view-binding references match layouts, and there are no duplicate view IDs or style items. This is source consistency validation only.

Added unit tests cover phone normalization, sustained overspeed and cooldown behavior, unknown/stale GPS, countdown boundaries, and family message wording. These tests have **not been executed** in this session.

APK compilation, Android lint, automated unit tests, visual rendering, and device checks remain pending. The first build was blocked by cache access; an approved attempt then failed to connect to its Gradle daemon. Permission for a retry without that daemon was declined. No updated APK is claimed or provided.

When build access is available, run:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --offline --no-daemon
```

On a device, first use Practice to verify sound, cancellation, rotation, and screen navigation. Check layout at narrow widths and large font settings. Real SMS/call verification requires dedicated consenting test contacts and a working SIM; none was sent or called during implementation.

## Platform limits still requiring device verification

Android can restrict launching phone activities from the background. The implementation requests the call and provides a tap-to-call notification fallback; it cannot guarantee that a background call connects. Full-screen alerts also depend on the device permission/settings. Countdown state survives screen recreation in the running app process; persistence across process termination or reboot is not implemented.

References: [Android background activity launch restrictions](https://developer.android.com/guide/components/activities/secure-bal), [Android 14 full-screen intent access](https://developer.android.com/about/versions/14/behavior-changes-14), [alarm audio focus](https://developer.android.com/media/optimize/audio-focus).
