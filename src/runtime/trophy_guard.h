#pragma once
// Trophies and cheats: a character that cheats were used with gets no trophies (achievements).
//
// The save (DRAKS0005.sl2) holds 10 characters, each at its own place: 0x2C0 + slot * 0x60010 (0x60010 bytes;
// an 11th entry after them is the game's menu data). A character's slot is read in full when it is loaded and
// rewritten as the game saves, so the slot last read or written in full is the character being played.
//
// While cheats are on (the Cheats tab's switch) and a cheat is on (a cheat file's cheat, or a built-in switch), and after a built-in one-off action (items to
// 99, souls, humanity), the character's slot is marked: <save folder>/trophies_off.txt, one line per slot
// ("DRAKS0005.sl2 6"). A marked character's achievement requests are not passed on. A new character (its name
// entered on the keyboard, then its slot written) starts unmarked, also in a slot a marked one had.
#include <cstddef>
#include <cstdint>
#include <string>

namespace dsr::trophies {

// From the file system: the game read or wrote `size` bytes at `off` in `path`.
void NoteSaveAccess(const std::string& path, int64_t off, size_t size, bool write);
// From the keyboard: a name was entered (a new character is being made).
void NoteNameEntered();
// From the built-in cheats: a one-off action was used on the character being played.
void NoteCheatAction();
// True when the character being played can get trophies; otherwise `why` says why.
bool Allowed(std::string* why);

}  // namespace dsr::trophies
