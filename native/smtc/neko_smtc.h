#pragma once

#include <wchar.h>

#ifdef __cplusplus
#define NEKO_SMTC_NOEXCEPT noexcept
extern "C" {
#else
#define NEKO_SMTC_NOEXCEPT
#endif

// Nonzero on success; zero if SMTC is unavailable or hwnd is invalid.
int __cdecl neko_smtc_init(void* hwnd) NEKO_SMTC_NOEXCEPT;
void __cdecl neko_smtc_track(const wchar_t* title, const wchar_t* artist,
                            const wchar_t* album, const wchar_t* cover) NEKO_SMTC_NOEXCEPT;
void __cdecl neko_smtc_state(int playing, int canNext, int canPrev,
                            long long posMs, long long durationMs) NEKO_SMTC_NOEXCEPT;
// Writes a seek position in milliseconds for action 5, zero for other actions.
int __cdecl neko_smtc_poll(long long* position) NEKO_SMTC_NOEXCEPT;
void __cdecl neko_smtc_clear(void) NEKO_SMTC_NOEXCEPT;
void __cdecl neko_smtc_close(void) NEKO_SMTC_NOEXCEPT;

#ifdef __cplusplus
}
#endif
#undef NEKO_SMTC_NOEXCEPT