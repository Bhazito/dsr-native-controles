#pragma once
// Built-in cheats (settings menu, Cheats tab): switches and one-off actions on the player's own data, found in
// the game's code for each known build (1.0.0 5a797a3a, 1.0.3 6569410c and df3766a2). Applied once a game frame
// on the game's main thread (Tick, from the frame limiter). Unknown builds: Supported() is false, nothing happens.
//
// Where things are (the same in the three builds unless noted):
//   WorldChrMan (a global) + 0x60 -> the player (PlayerIns, the game's entity 10000; main+0x11cc30 in 1.0.3)
//   player + 0x388 / 0x38c HP / max HP, + 0x398 / 0x39c stamina / max ("HP : [%d / %d]" debug view)
//   player + 0x4b3 bit 0: "No Goods Consume" (items are not used up), + 0x508 -> PlayerGameData
//   PlayerGameData + 0x84 humanity (clamped 0..99 by the game), + 0x94 souls ("Player Game Data" debug view)
//   PlayerGameData + 0x2a0 (1.0.0: + 0x260) EquipGameData: inventory entries of 0x1c bytes (type, id, quantity,
//     ..., durability at + 0x14), the array at + 0x158 below the key-item split (+ 0x148), + 0x160 from it,
//     the last index at + 0x188 (main+0x251ba4 in 1.0.3 reads an equipped item's durability that way)
//   ChrDbg flags (a global block of bytes, the debug menu's "Player No Dead", "All No Arrow Consume", ...):
//     + 0 player no dead, + 4 no arrow consume, + 5 no spell-use consume

#include <cstdint>
#include <string>

namespace dsr::cheats::builtin {

enum Toggle { kInfiniteHp, kInfiniteStamina, kItemsKept, kInfiniteSpells, kNoDurabilityLoss, kHumanity99, kKeepSouls,
              kToggles };
// settings.txt keys of the switches (cheat_inf_hp, ...), in Toggle order.
extern const char* const kKeys[kToggles];

// Picks the addresses for the running game's build (after the main module is loaded). False: unknown build.
bool Init();
bool Supported();
void Set(int toggle, bool on);
bool Get(int toggle);
// One-off actions, done at the next game frame: consumables and materials owned to 99, souls added, humanity set.
void ItemsTo99();
void AddSouls(int souls);
void SetHumanity(int humanity);
// Once a game frame, on the game's main thread.
void Tick();

// The player's numbers for the second screen (dual-screen devices), as of the last game frame. Read from any
// thread. Estus: the inventory's Estus Flask entry (goods ids 200-215: an even id is the empty flask, an odd id
// the filled one; (id - 200) / 2 is its reinforcement level), looked at every 15 frames.
constexpr int kMaxEffects = 19, kMaxGauges = 4;
struct PlayerStatus {
    int32_t hp, max_hp, sp, max_sp, souls, humanity;
    int32_t estus;        // drinks left; -1: no flask found
    int32_t estus_level;  // +0..+7; -1: no flask found
    int32_t chr_type;     // PlayerGameData +0xa4 (the game's debug menu calls it ChrType): 8 hollow, 0 human
    // Equipment, as param ids (EquipParamWeapon / EquipParamGoods / Magic); -1: none or not known yet.
    int32_t left_weapon, right_weapon;  // the weapon in use in each hand
    int32_t item, item_count;           // the quick item selected (as on the HUD) and how many
    int32_t spell, spell_uses;          // the spell selected and its uses left
    // Buff and status icons, as the HUD's row under the stamina gauge (icon ids: 5000+ the HUD's state icons, others
    // as items), in the HUD's order.
    int32_t effect_count;
    int32_t effects[kMaxEffects];
    // Poison, toxin, bleeding and curse bars, as the HUD's: icon (6000 bleeding, 6001 toxin, 6002 poison, 6003 curse),
    // mode (0: building up, 1: the ailment's time left) and how full, in thousandths.
    int32_t gauge_count;
    struct Gauge {
        int32_t icon, mode, permille;
    } gauges[kMaxGauges];
};
// False when there is no player (title screen, loading); `out` is then left as it was.
bool GetStatus(PlayerStatus* out);

}  // namespace dsr::cheats::builtin
