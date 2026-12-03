# NEKOPLAY Windows SMTC bridge

`neko_smtc.dll` publishes the existing desktop player's metadata, artwork and playback timeline to Windows System Media Transport Controls. It attaches to NEKOPLAY's top-level HWND via `ISystemMediaTransportControlsInterop::GetForWindow`; it does not start another player or process.

## Build and deploy

From the repository root in a Visual Studio Developer PowerShell with MSVC, CMake, and a Windows 10/11 SDK with C++/WinRT headers:

```powershell
./native/smtc/build.ps1 -Stage
```

The script builds x64 Release by default. `-Stage` copies the DLL to `desktop/resources/windows/neko_smtc.dll`; omit it to build without staging. Add `-Test` to run the smoke test, or `-CMake <path>` if CMake is not on `PATH`.

Equivalent build/test commands without staging:

```powershell
cmake -S native/smtc -B native/smtc/build -A x64
cmake --build native/smtc/build --config Release
ctest --test-dir native/smtc/build -C Release --output-on-failure
```

Use a Visual Studio CMake generator and match `-A` to the JVM architecture. The output is `native/smtc/build/Release/neko_smtc.dll`. Use `-DBUILD_TESTING=OFF` at configure time if only the DLL is needed. No separate VC++ redistributable is needed for the DLL.

Stage the DLL as `desktop/resources/windows/neko_smtc.dll` for local runs and packaging. In a packaged application, place `neko_smtc.dll` directly under the Compose app resources directory (`compose.application.resources.dir`). Do not rename the DLL.

## Calling contract

All six exports in `neko_smtc.h` use the C ABI and `cdecl`. Call `neko_smtc_init(hwnd)` with a live, process-owned top-level HWND, typically from its UI thread after the window becomes displayable. It returns `1` on success or `0` on failure; repeated initialization of the same HWND is safe. Calls are serialized and WinRT callbacks only enqueue commands; they never call into the player.

- `neko_smtc_track(title, artist, album, cover)` copies null-terminated UTF-16 metadata for the current track. Null strings are treated as empty. Artwork is optional: HTTP(S) URIs are passed to WinRT as stream references for Windows to fetch, and `file:` URIs or local paths are opened read-only and published as streams. Use an actual image file and keep it available while published. Empty, invalid or unavailable artwork does not prevent metadata from being published.
- `neko_smtc_state(playing, canNext, canPrev, posMs, durationMs)` publishes playback and enables the session. Call it after publishing a track and when playback or the timeline changes. Flags are zero or nonzero. Times are signed 64-bit milliseconds. Pass a zero duration for unknown duration; seek commands are ignored until duration is positive.
- `neko_smtc_poll(position)` pops one command: `0` none, `1` play, `2` pause, `3` next, `4` previous, `5` seek. Only seek returns a position, in milliseconds. Other actions write zero if the output pointer is non-null. Drain by polling until `0`; if the 64-entry FIFO fills, the oldest command is dropped.
- `neko_smtc_clear()` discards pending commands, clears and disables the session, and preserves the HWND binding for the next track.
- `neko_smtc_close()` unsubscribes, clears the session and allows reinitialization. Call it before destroying the HWND. The DLL stays mapped until process exit so any WinRT callback that was already dispatched can safely return.

The smoke test uses a real HWND and `GetForWindow` to verify metadata, a readable local file URI stream, playback flags, calls from another thread, and clear/close/reinitialize behavior. To verify shell input manually, play a track in packaged NEKOPLAY, open Windows' media controls, then try play/pause, next/previous, and seeking on a shell surface that offers a timeline. Check that the player follows the command and publishes the resulting state.
