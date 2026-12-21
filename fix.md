# Fix guide and bug log

## How to fix
1. Reproduce and read Logcat first.
2. Find the root cause; change only what is needed.
3. Build, retest the bug and the basic record/stop flow.
4. Log it below, commit as `fix(Fxx): ...`, push.
5. After 2 failed attempts, stop and explain the problem to me.

## Likely problems
| Problem | Check |
|---|---|
| Crash on start (SecurityException) | Start the foreground service with its type before `getMediaProjection()` |
| Crash on second recording | New consent each time; one `createVirtualDisplay()` per projection; register the callback first |
| Encoder `configure()` fails | Even/aligned size, lower bitrate, H.264 fallback |
| File will not play | Stop order: end of stream, drain, stop muxer, release |
| Audio out of sync | One monotonic clock for timestamps; subtract paused time |
| No internal audio | Source app may block playback capture |
| Video not in Gallery | Set `IS_PENDING` to 0 |
| Huge files or dropped frames | Lower the bitrate constant |

## Bug log
| Date | Feature | Bug | Cause | Fix | Commit |
|---|---|---|---|---|---|
