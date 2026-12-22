// The game's HUD and screens, for the second screen of dual-screen devices (Companion.java): hiding parts of the
// HUD, and telling the title screen, loading screens and play apart.
#pragma once

#include <cstdint>

namespace dsr {
namespace loader {
struct NsoImage;
}
namespace hud {

// What is hidden. kShown: the game's HUD as normal. kCompanion: what the second screen shows (HP / stamina gauges,
// humanity counter, souls). kAll: also the equipped item slots with their names, the status bars and buff icons.
// Never hidden: boss and enemy HP bars, the lock-on cursor, the area name, messages.
enum Level { kShown = 0, kCompanion = 1, kAll = 2 };

// Finds the HUD dialogs once the game image is loaded and relocated, before guest code starts.
void Init(uintptr_t base, const loader::NsoImage& nso);

// The wanted level, from any thread; applied by Tick.
void SetLevel(int level);

// Once a game frame, on the game's main thread: applies the level to the live HUD.
void Tick();

// What the game is showing: kOther (boot logos, menus before play), kLoading (a loading screen),
// kPlaying (in the world, the HUD running), kTitle (active title probe only). From any thread.
enum Phase { kOther = 0, kLoading = 1, kPlaying = 2, kTitle = 3 };
int CurrentPhase();

}  // namespace hud
}  // namespace dsr
