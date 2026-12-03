#include "neko_smtc.h"

#include <windows.h>
#include <shlwapi.h>
#include <SystemMediaTransportControlsInterop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <winrt/Windows.Storage.Streams.h>

#include <cstdio>
#include <thread>

namespace {
using namespace winrt;
using namespace winrt::Windows::Media;

// Read a known local file through the stream reference published to Windows.
// An actual image is not needed here: this exercises URI-to-stream resolution.
bool check_file_cover(const SystemMediaTransportControlsDisplayUpdater& display) {
    wchar_t path[MAX_PATH];
    const auto length = GetModuleFileNameW(nullptr, path, MAX_PATH);
    if (!length || length >= MAX_PATH) return false;
    wchar_t uri[4096];
    DWORD size = 4096;
    check_hresult(UrlCreateFromPathW(path, uri, &size, 0));
    neko_smtc_track(L"File cover", nullptr, nullptr, uri);
    auto image = display.Thumbnail();
    if (!image) return false;
    bool readable = false;
    std::thread reader([ref = make_agile(image), &readable] {
        init_apartment();
        try { readable = ref.get().OpenReadAsync().get().Size() > 0; }
        catch (...) { }
        uninit_apartment();
    });
    reader.join();
    return readable;
}

int check(HWND window) {
    long long position = -1;
    if (neko_smtc_init(nullptr) || neko_smtc_poll(&position) || position != 0) return 1;
    if (!neko_smtc_init(window) || !neko_smtc_init(window)) return 2;

    auto factory = get_activation_factory<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>();
    SystemMediaTransportControls controls{nullptr};
    check_hresult(factory->GetForWindow(window, guid_of<ISystemMediaTransportControls>(), put_abi(controls)));
    if (controls.IsEnabled()) return 3;

    // This thread has no pre-existing COM apartment; the window thread is STA.
    std::thread worker([] {
        neko_smtc_track(L"Smoke title", L"Smoke artist", L"Smoke album", L"https://[");
        neko_smtc_state(1, 1, 0, 1200, 4000);
    });
    worker.join();
    auto display = controls.DisplayUpdater();
    auto music = display.MusicProperties();
    if (display.Type() != MediaPlaybackType::Music || music.Title() != L"Smoke title" ||
        music.Artist() != L"Smoke artist" || music.AlbumTitle() != L"Smoke album") return 4;
    if (!controls.IsEnabled() || controls.PlaybackStatus() != MediaPlaybackStatus::Playing ||
        !controls.IsPlayEnabled() || !controls.IsPauseEnabled() || !controls.IsNextEnabled() ||
        controls.IsPreviousEnabled()) return 5;
    if (!check_file_cover(display)) return 11;

    neko_smtc_clear();
    if (controls.IsEnabled() || controls.PlaybackStatus() != MediaPlaybackStatus::Closed ||
        display.Type() != MediaPlaybackType::Unknown || neko_smtc_poll(nullptr)) return 6;
    neko_smtc_track(nullptr, nullptr, nullptr, nullptr);
    neko_smtc_state(0, 0, 1, -100, -100);
    if (!controls.IsEnabled() || controls.PlaybackStatus() != MediaPlaybackStatus::Paused ||
        controls.IsNextEnabled() || !controls.IsPreviousEnabled()) return 7;

    neko_smtc_close();
    neko_smtc_close();
    neko_smtc_state(1, 1, 1, 100, 100);
    if (controls.IsEnabled() || neko_smtc_poll(nullptr) || !neko_smtc_init(window)) return 8;
    return 0;
}
} // namespace

int main() {
    const auto window = CreateWindowExW(0, L"STATIC", L"NEKOPLAY SMTC smoke", WS_OVERLAPPEDWINDOW,
                                       0, 0, 250, 120, nullptr, nullptr, GetModuleHandleW(nullptr), nullptr);
    if (!window) return 9;
    int result = 10;
    try {
        init_apartment(apartment_type::single_threaded);
        try {
            result = check(window);
        } catch (const hresult_error& error) {
            std::fwprintf(stderr, L"WinRT error 0x%08X: %ls\n", static_cast<unsigned>(error.code().value),
                          error.message().c_str());
        }
        neko_smtc_close();
        uninit_apartment();
    } catch (...) { }
    DestroyWindow(window);
    if (result) std::fprintf(stderr, "SMTC smoke failed at check %d\n", result);
    return result;
}
