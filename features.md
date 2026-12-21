# Recora: Features

Targets: Samsung Galaxy A16 5G and A17 5G. Kotlin, minSdk 34, targetSdk latest stable.
Build in this order. One feature = one commit.

## F01 Project setup
Gradle project, package `com.arafat.recora`, `.gitignore` (keystore, `*.jks`, `keystore.properties`, `local.properties`, build folders), README.
**Done when:** debug APK builds.

## F02 About-only launcher
The app icon opens one About screen: name, version, developer, how to add the quick tile, permissions and why, GitHub link. No record button, settings or video list.
**Done when:** nothing else is reachable from the icon.

## F03 Quick Settings tile
`TileService` named "Screen recorder". Tap starts the flow, tap again stops. Active/inactive state matches the service. Request to add the tile from About (`requestAddTileService`).
**Done when:** works from the Quick Panel with the app closed.

## F04 Sound dialog and permissions
Transparent dialog from the tile, One UI style: No sound / Media sounds / Media sounds and mic, then Start. Remember the last choice. Ask only for needed permissions, then the system MediaProjection consent. Use `MediaProjectionConfig.createConfigForDefaultDisplay()` to record the whole screen.
**Done when:** cancel at any step leaves no service or file behind.

## F05 Countdown and recording service
3-2-1 countdown, not visible in the video. Foreground service (type `mediaProjection`, plus `microphone` when used) with `MediaProjection` + `MediaCodec` + `MediaMuxer`.
**Done when:** a 1-minute video records and plays.

## F06 Video quality
- Native display resolution, read at runtime (no hardcoding), rounded to values the encoder accepts.
- 60 fps output. Set `KEY_FRAME_RATE` 60 and `KEY_MAX_FPS_TO_ENCODER` 60; repeat the previous frame on static screens.
- HEVC, fallback H.264.
- Bitrate: the highest value from `VideoCapabilities.getBitrateRange()`. If `configure()` fails, step down 20% and retry. Keep this in one constant/function.
**Done when:** resolution, fps and real bitrate are verified with `ffprobe` on both phones.

## F07 Audio
Internal audio via `AudioPlaybackCapture`, optional mic mixed in. AAC 48 kHz stereo, 320 kbps, in sync with video.
**Done when:** all three sound modes work over a 10-minute recording.

## F08 Save to gallery
MediaStore, `DCIM/Screen recordings`, name `Screen_Recording_YYYYMMDD_HHMMSS.mp4`, `IS_PENDING` while writing.
**Done when:** the video appears in Samsung Gallery right after stop.

## F09 Controls
Notification and floating toolbar: timer, pause/resume, stop, mic mute. Toolbar is draggable and collapsible.
**Done when:** paused time is not in the video.

## F10 Drawing and selfie camera
Toolbar buttons for pen/eraser overlay and a draggable, resizable front-camera bubble.
**Done when:** both appear in the video and close on stop.

## F11 Safe stopping
Stop cleanly on screen lock, projection revoked, low storage, incoming system stop.
**Done when:** every case leaves a playable file.

## F12 Release
App icon, tile icon (user's image), signed release build from a local `keystore.properties`.
**Done when:** signed APK/AAB installs.

## Android limits (do not try to bypass)
- The system consent prompt appears on every new recording.
- A recording notification is mandatory.
- Phone/VoIP call audio and protected (`FLAG_SECURE`) screens cannot be captured.
- The floating toolbar will be visible in the video; collapsing it keeps it small.
- "Show taps" must be enabled by the user in Developer options.
