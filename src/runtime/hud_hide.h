// Hiding the game's HUD while the second screen (dual-screen devices, Companion.java) shows it.
#pragma once

#include <cstdint>

namespace dsr {
namespace loader {
struct NsoImage;
}
namespace hud {

// What is hidden. kShown: the game's HUD as normal. kCompanion: what the second screen shows (HP / stamina /
// humanity gauge, souls). kAll: also the equipped item slots and the status (poison, bleed...) bars.
enum Level { kShown = 0, kCompanion = 1, kAll = 2 };

// Finds the HUD dialogs once the game image is loaded and relocated (before or after guest code starts).
void Init(uintptr_t base, const loader::NsoImage& nso);

// Applies at once, from any thread: a vtable pointer is swapped, the game draws or skips that dialog next frame.
void SetLevel(int level);

}  // namespace hud
}  // namespace dsr
