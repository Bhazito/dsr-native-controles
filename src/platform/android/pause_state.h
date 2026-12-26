#pragma once

namespace dsr::android {

// Owned by the activity glue and UI callbacks. The caller serializes changes with
// application of the combined state so a delayed menu dismissal cannot resume a stopped game.
struct PauseState {
    enum class Reason { Background, Menu, ScreenOff, Continue };
    bool background = true;
    bool menu = false;
    bool screen_off = false;
    bool wait_continue = false;  // back from the background: held until the player taps Continue

    bool Set(Reason reason, bool held) {
        switch (reason) {
            case Reason::Background: background = held; break;
            case Reason::Menu: menu = held; break;
            case Reason::ScreenOff: screen_off = held; break;
            case Reason::Continue: wait_continue = held; break;
        }
        return background || menu || screen_off || wait_continue;
    }
};

}  // namespace dsr::android
