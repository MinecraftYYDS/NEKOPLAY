#include "neko_smtc.h"

#include <windows.h>
#include <roapi.h>
#if __has_include(<shcore.h>)
#include <shcore.h>
#else
// Some SDK distributions ship Shcore.lib but omit the documented header.
extern "C" HRESULT WINAPI CreateRandomAccessStreamOnFile(PCWSTR, DWORD, REFIID, void**);
#endif
#include <shlwapi.h>
#include <SystemMediaTransportControlsInterop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <winrt/Windows.Storage.h>
#include <winrt/Windows.Storage.Streams.h>

#include <algorithm>
#include <array>
#include <limits>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>

namespace {
using namespace winrt;
using namespace winrt::Windows::Foundation;
using namespace winrt::Windows::Media;
using namespace winrt::Windows::Storage::Streams;

// Each caller can use its existing apartment (e.g. AWT's STA), or borrow an MTA.
struct Apartment {
    Apartment() {
        auto hr = RoInitialize(RO_INIT_MULTITHREADED);
        if (hr == RPC_E_CHANGED_MODE) hr = RoInitialize(RO_INIT_SINGLETHREADED);
        check_hresult(hr);
    }
    ~Apartment() { RoUninitialize(); }
    Apartment(const Apartment&) = delete;
    Apartment& operator=(const Apartment&) = delete;
};

template <typename F> void best_effort(F&& work) noexcept {
    try { work(); } catch (...) { }
}

struct Command {
    int action = 0;
    long long position = 0;
};

// Dispatch never takes the API mutex or calls back into the host. Each session
// owns its own queue, so a delayed callback from an old session cannot leak in.
class Commands {
public:
    void configure(bool enabled, long long duration = 0) {
        std::lock_guard lock(mutex_);
        enabled_ = enabled;
        duration_ = duration;
        if (!enabled_) head_ = size_ = 0;
    }

    void push(Command command) {
        std::lock_guard lock(mutex_);
        if (!enabled_) return;
        if (command.action == 5) {
            if (duration_ == 0) return;
            command.position = std::clamp(command.position, 0LL, duration_);
        }
        if (size_ == entries_.size()) {
            head_ = (head_ + 1) % entries_.size();
            --size_;
        }
        entries_[(head_ + size_) % entries_.size()] = command;
        ++size_;
    }

    Command pop() {
        std::lock_guard lock(mutex_);
        if (size_ == 0) return {};
        const auto command = entries_[head_];
        head_ = (head_ + 1) % entries_.size();
        --size_;
        return command;
    }

private:
    std::mutex mutex_;
    std::array<Command, 64> entries_{};
    size_t head_ = 0;
    size_t size_ = 0;
    bool enabled_ = false;
    long long duration_ = 0;
};

constexpr long long ticks_per_ms = 10'000;
constexpr auto max_ms = (std::numeric_limits<long long>::max)() / ticks_per_ms;

void set_timeline(const SystemMediaTransportControls& controls, long long pos, long long duration) {
    SystemMediaTransportControlsTimelineProperties timeline;
    timeline.StartTime(TimeSpan{0});
    timeline.MinSeekTime(TimeSpan{0});
    timeline.EndTime(TimeSpan{duration * ticks_per_ms});
    timeline.MaxSeekTime(TimeSpan{duration * ticks_per_ms});
    timeline.Position(TimeSpan{pos * ticks_per_ms});
    controls.UpdateTimelineProperties(timeline);
}

void reset_controls(const SystemMediaTransportControls& controls) noexcept {
    best_effort([&] { controls.IsEnabled(false); });
    best_effort([&] { controls.PlaybackStatus(MediaPlaybackStatus::Closed); });
    best_effort([&] { controls.IsPlayEnabled(false); });
    best_effort([&] { controls.IsPauseEnabled(false); });
    best_effort([&] { controls.IsNextEnabled(false); });
    best_effort([&] { controls.IsPreviousEnabled(false); });
    best_effort([&] {
        if (controls.try_as<ISystemMediaTransportControls2>()) set_timeline(controls, 0, 0);
    });
    best_effort([&] {
        auto display = controls.DisplayUpdater();
        display.ClearAll();
        display.Update();
    });
}

struct Session {
    HWND window = nullptr;
    agile_ref<SystemMediaTransportControls> controls;
    std::shared_ptr<Commands> commands = std::make_shared<Commands>();
    event_token button_token{};
    event_token seek_token{};
    bool subscribed_button = false;
    bool subscribed_seek = false;

    void stop(const SystemMediaTransportControls& resolved) noexcept {
        best_effort([&] { commands->configure(false); });
        if (subscribed_seek) resolved.PlaybackPositionChangeRequested(seek_token);
        if (subscribed_button) resolved.ButtonPressed(button_token);
        reset_controls(resolved);
    }
};

std::mutex api_mutex;
std::unique_ptr<Session> session;
int module_anchor;

void close_session() {
    auto old = std::move(session);
    if (old) {
        old->commands->configure(false);
        old->stop(old->controls.get());
    }
}

RandomAccessStreamReference file_thumbnail(const wchar_t* path) {
    IRandomAccessStream stream{nullptr};
    constexpr auto read = static_cast<DWORD>(winrt::Windows::Storage::FileAccessMode::Read);
    check_hresult(CreateRandomAccessStreamOnFile(path, read, guid_of<IRandomAccessStream>(), put_abi(stream)));
    return RandomAccessStreamReference::CreateFromStream(stream);
}

RandomAccessStreamReference thumbnail(const wchar_t* cover) {
    if (!cover || !*cover) return nullptr;
    const std::wstring_view input(cover);
    const auto colon = input.find(L':');
    const auto slash = input.find_first_of(L"/\\");
    if (colon > 1 && colon != input.npos && (slash == input.npos || colon < slash)) {
        Uri uri(cover);
        const auto scheme = uri.SchemeName();
        if (scheme == L"http" || scheme == L"https") {
            return RandomAccessStreamReference::CreateFromUri(uri);
        }
        if (scheme == L"file") {
            // CreateFromUri does not open local file: URLs on desktop Windows.
            DWORD size = 32'768;
            std::wstring path(size, L'\0');
            check_hresult(PathCreateFromUrlW(cover, path.data(), &size, 0));
            return file_thumbnail(path.c_str());
        }
        return nullptr;
    }
    const auto required = GetFullPathNameW(cover, 0, nullptr, nullptr);
    if (!required) return nullptr;
    std::wstring path(required, L'\0');
    const auto length = GetFullPathNameW(cover, required, path.data(), nullptr);
    if (!length || length >= required) return nullptr;
    return file_thumbnail(path.c_str());
}
} // namespace

int __cdecl neko_smtc_init(void* hwnd) noexcept {
    try {
        auto window = static_cast<HWND>(hwnd);
        DWORD pid = 0;
        if (!window || !GetWindowThreadProcessId(window, &pid) || pid != GetCurrentProcessId()) return 0;
        const Apartment apartment;
        std::lock_guard lock(api_mutex);
        if (session && session->window == window) return 1;

        auto factory = get_activation_factory<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>();
        SystemMediaTransportControls controls{nullptr};
        check_hresult(factory->GetForWindow(window, guid_of<ISystemMediaTransportControls>(), put_abi(controls)));

        // Unsubscribing cannot recall a delegate already dispatched by Windows.
        // Keep the DLL code mapped until exit even if its host releases the library.
        HMODULE module = nullptr;
        if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN,
                                reinterpret_cast<LPCWSTR>(&module_anchor), &module)) return 0;

        close_session();
        auto next = std::make_unique<Session>();
        next->window = window;
        next->controls = make_agile(controls);
        try {
            reset_controls(controls);
            next->button_token = controls.ButtonPressed([queue = next->commands](auto const&, auto const& args) {
                best_effort([&] {
                    switch (args.Button()) {
                    case SystemMediaTransportControlsButton::Play:     queue->push({1, 0}); break;
                    case SystemMediaTransportControlsButton::Pause:    queue->push({2, 0}); break;
                    case SystemMediaTransportControlsButton::Next:     queue->push({3, 0}); break;
                    case SystemMediaTransportControlsButton::Previous: queue->push({4, 0}); break;
                    default: break;
                    }
                });
            });
            next->subscribed_button = true;
            if (controls.try_as<ISystemMediaTransportControls2>()) {
                next->seek_token = controls.PlaybackPositionChangeRequested(
                    [queue = next->commands](auto const&, auto const& args) {
                        best_effort([&] {
                            queue->push({5, args.RequestedPlaybackPosition().count() / ticks_per_ms});
                        });
                    });
                next->subscribed_seek = true;
            }
        } catch (...) {
            next->stop(controls);
            throw;
        }
        session = std::move(next);
        return 1;
    } catch (...) { return 0; }
}

void __cdecl neko_smtc_track(const wchar_t* title, const wchar_t* artist,
                            const wchar_t* album, const wchar_t* cover) noexcept {
    best_effort([&] {
        const Apartment apartment;
        std::lock_guard lock(api_mutex);
        if (!session) return;
        auto display = session->controls.get().DisplayUpdater();
        display.ClearAll();
        display.Type(MediaPlaybackType::Music);
        auto music = display.MusicProperties();
        music.Title(title ? title : L"");
        music.Artist(artist ? artist : L"");
        music.AlbumTitle(album ? album : L"");
        best_effort([&] {
            if (auto image = thumbnail(cover)) display.Thumbnail(image);
        });
        display.Update();
    });
}

void __cdecl neko_smtc_state(int playing, int canNext, int canPrev,
                            long long posMs, long long durationMs) noexcept {
    best_effort([&] {
        const Apartment apartment;
        std::lock_guard lock(api_mutex);
        if (!session) return;
        auto controls = session->controls.get();
        const auto duration = std::clamp(durationMs, 0LL, max_ms);
        const auto pos = std::clamp(posMs, 0LL, duration);
        controls.IsPlayEnabled(true);
        controls.IsPauseEnabled(true);
        controls.IsNextEnabled(canNext != 0);
        controls.IsPreviousEnabled(canPrev != 0);
        controls.PlaybackStatus(playing ? MediaPlaybackStatus::Playing : MediaPlaybackStatus::Paused);
        if (session->subscribed_seek) best_effort([&] { set_timeline(controls, pos, duration); });
        session->commands->configure(true, duration);
        controls.IsEnabled(true);
    });
}

int __cdecl neko_smtc_poll(long long* position) noexcept {
    if (position) *position = 0;
    try {
        std::lock_guard lock(api_mutex);
        if (!session) return 0;
        const auto command = session->commands->pop();
        if (position) *position = command.position;
        return command.action;
    } catch (...) { return 0; }
}

void __cdecl neko_smtc_clear() noexcept {
    best_effort([] {
        const Apartment apartment;
        std::lock_guard lock(api_mutex);
        if (!session) return;
        session->commands->configure(false);
        reset_controls(session->controls.get());
    });
}

void __cdecl neko_smtc_close() noexcept {
    best_effort([] {
        const Apartment apartment;
        std::lock_guard lock(api_mutex);
        close_session();
    });
}
