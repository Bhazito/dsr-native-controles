#include "runtime/builtin_cheats.h"
#include "runtime/hud_hide.h"
#include "runtime/cheats.h"
#include "runtime/trophy_guard.h"

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <functional>
#include <string>
#include <unordered_map>

#include "common/log.h"
#include "hle/os/heap.h"
#include "runtime/runtime.h"

namespace dsr::cheats::builtin {
namespace {
constexpr const char* kTag = "cheats";

struct Build {
    const char* id;
    uint64_t wcm_got, wcm_var;     // WorldChrMan: the GOT slot the game loads it through, and the variable
    uint64_t dbg_got, dbg_var;     // ChrDbg flags: the same
    uint64_t egd_code;             // `ldr x8, [x20, #0x508]; add x0, x8, #egd` before an EquipGameData call
    uint32_t egd_word, egd;        // that add's instruction word, and the offset
};
constexpr Build kBuilds[] = {
    {"6569410c", 0x226e648, 0x22c3638, 0x2277030, 0x22c3668, 0x2fabd4, 0x910a8100, 0x2a0},
    {"df3766a2", 0x2272638, 0x22c7638, 0x227b020, 0x22c7668, 0x2fabd4, 0x910a8100, 0x2a0},
    {"5a797a3a", 0x227aa30, 0x22cf620, 0x22833f0, 0x22cf658, 0x305b30, 0x91098100, 0x260},
};
constexpr uint32_t kLdrPlayerGameData = 0xf9428688;  // ldr x8, [x20, #0x508]

const Build* g_b = nullptr;
uintptr_t g_base = 0;
std::atomic<uint32_t> g_on{0};
std::atomic<bool> g_items99{false};
std::atomic<int> g_add_souls{0};
std::atomic<int> g_set_humanity{-1};
uint32_t g_applied = 0;  // toggles whose game state was set (to undo when turned off)

template <typename T>
T* At(uint8_t* p, size_t off) {
    return reinterpret_cast<T*>(p + off);
}
bool Valid(const void* p, size_t size) {
    return p && hle::os::GuestHeapContains(p) &&
           hle::os::GuestHeapContains(static_cast<const uint8_t*>(p) + size - 1);
}
uint8_t* Ptr(uint8_t* p, size_t off) {
    if (!Valid(p, off + 8)) return nullptr;
    uint8_t* q = *At<uint8_t*>(p, off);
    return Valid(q, 0x10) ? q : nullptr;
}
uint8_t* Global(uint64_t var) { return *reinterpret_cast<uint8_t**>(g_base + var); }
uint8_t* Flags() { return reinterpret_cast<uint8_t*>(g_base + g_b->dbg_var); }

// Inventory entries (see the header): calls f(entry, index, key_item) for each one that looks like an item.
template <typename F>
void ForEachItem(uint8_t* pgd, F f) {
    uint8_t* egd = pgd + g_b->egd;
    if (!Valid(egd, 0x190)) return;
    const int32_t split = *At<int32_t>(egd, 0x148), last = *At<int32_t>(egd, 0x188);
    if (last < 0 || last > 8192 || split < 0) return;
    uint8_t* arr[2] = {*At<uint8_t*>(egd, 0x158), *At<uint8_t*>(egd, 0x160)};
    for (int32_t i = 0; i <= last; i++) {
        const bool key = i >= split;
        uint8_t* a = arr[key ? 1 : 0];
        if (!a) continue;
        uint8_t* e = a + size_t(i) * 0x1c;
        if (!Valid(e, 0x1c)) continue;
        const uint32_t type = *At<uint32_t>(e, 0);
        const int32_t id = *At<int32_t>(e, 4), qty = *At<int32_t>(e, 8);
        if ((type != 0 && type != 0x10000000 && type != 0x20000000 && type != 0x40000000) || id < 0 || qty < 1 ||
            qty > 9999)
            continue;
        f(e, i, key);
    }
}

struct Worn {
    int32_t id;
    int32_t best;
};
std::unordered_map<int32_t, Worn> g_worn;  // inventory index -> item and its highest durability seen
uint8_t* g_last_player = nullptr;
int32_t g_alive_souls = -1, g_alive_humanity = -1;
bool g_was_dead = false;

// The second screen's snapshot (GetStatus): written on the game's main thread, read by the UI thread. A torn
// read across fields only lasts one poll; each field is whole.
enum { kHp, kMaxHp, kSp, kMaxSp, kSouls, kHumanity, kEstus, kEstusLevel, kChrType, kLeft, kRight, kItem, kItemCount,
       kSpell, kSpellUses, kEffectCount, kEffect0, kGaugeCount = kEffect0 + kMaxEffects,
       kGauge0, kStatusFields = kGauge0 + 3 * kMaxGauges };
int32_t g_chr_type_logged = -1000;
std::atomic<int32_t> g_status[kStatusFields];
std::atomic<bool> g_status_valid{false};
uint32_t g_status_frame = 0;
int32_t g_estus_logged = -2;
uint8_t* g_status_player = nullptr;  // the Estus entry last logged (id * 100 + drinks), to log each change once

// ---- equipment (second screen) ------------------------------------------------------------------------------
//
// EquipGameData (pgd + g_b->egd), as read by the game's own HUD (1.0.0: the update at 0x4da55c and its gear check
// at 0x4daea8, whose offsets are from PlayerGameData; egd is pgd + 0x260 there):
//   +0x24   the inventory index of each of 20 slots (0 left 1, 1 right 1, 2 left 2, 3 right 2, 4-7 arrows and bolts,
//           8-11 armour, 12 -, 13-14 rings, 15-19 quick items)
//   +0x8c / +0x90  which left / right weapon is in use (0 or 1: slot 2x / 2x + 1)
//   +0xa4   the same 20 slots as item (param) ids, -1 empty
//   +0x138 / +0x148 / +0x158 / +0x160  the inventory (see ForEachItem)
//   +0x1a0  -> the attunement (MagicData): 12 entries of (spell id, uses) from +0x18, the selected one's index at
//           +0x78 (the HUD: 0x4dad78, then 0x25dbcc which returns entry[i].id for i 0..11); uses are in
//           thirds (shown / 3)
//   +0x1d4  the inventory index of the quick item selected (the HUD: 0x4dabd4)
void UpdateEquipment(uint8_t* pgd, const std::function<void(int, int32_t)>& put) {
    uint8_t* egd = pgd + g_b->egd;
    int32_t left = -1, right = -1, item = -1, count = -1, spell = -1, uses = -1;
    if (Valid(egd, 0x1e0)) {
        const auto slot_id = [&](int slot) { return *At<int32_t>(egd, 0xa4 + 4 * slot); };
        const int32_t l = *At<int32_t>(egd, 0x8c), r = *At<int32_t>(egd, 0x90);
        if (l == 0 || l == 1) left = slot_id(2 * l);
        if (r == 0 || r == 1) right = slot_id(2 * r + 1);

        // The quick item: its inventory entry, as the HUD reads it.
        const int32_t index = *At<int32_t>(egd, 0x1d4);
        const int32_t used = *At<int32_t>(egd, 0x138), split = *At<int32_t>(egd, 0x148);
        if (index >= 0 && index < used && index < 8192) {
            uint8_t* a = *At<uint8_t*>(egd, index >= split ? 0x160 : 0x158);
            uint8_t* e = a ? a + size_t(index) * 0x1c : nullptr;
            if (Valid(e, 0x1c) && *At<uint32_t>(e, 0) == 0x40000000) {
                item = *At<int32_t>(e, 4);
                count = *At<int32_t>(e, 8);
            }
        }

        // The spell: the attunement's selected entry.
        uint8_t* magic = Ptr(egd, 0x1a0);
        if (magic && Valid(magic, 0x7c)) {
            const int32_t sel = *At<int32_t>(magic, 0x78);
            if (sel >= 0 && sel < 12) {
                const int32_t id = *At<int32_t>(magic, 0x18 + 8 * sel);
                if (id >= 0) {
                    spell = id;
                    // Uses are kept in thirds: attuning sets maxQuantity * 3 (0x25d474), so Fireball's 8 is 24.
                    const int32_t thirds = *At<int32_t>(magic, 0x1c + 8 * sel);
                    uses = thirds < 0 ? -1 : (thirds + 2) / 3;
                }
            }
        }
    }
    put(kLeft, left);
    put(kRight, right);
    put(kItem, item);
    put(kItemCount, count);
    put(kSpell, spell);
    put(kSpellUses, uses);
}

// ---- status effects (second screen) ------------------------------------------------------------------------
//
// Buff and status icons, as the HUD's row under the stamina gauge shows them (1.0.0: FrpgMenuDlgPCGauge's
// "icon_state00-18", filled each frame through main+0x50fec0 from the player's effects by main+0x3444c4):
//   player + kSpEffect (0x248) -> SpecialEffect; its + 8: the first active effect, each one + 0x38 the next.
//   An effect: + 0x00 time left (counts down, -1 for no end), + 0x14 flags, + 0x28 its SpEffectParam id, + 0x30 ->
//   its SpEffectParam row, whose first field is iconId. An effect shows its icon when (flags & 0x800c0003) == 0, or
//   when it is effect 1502 whatever its flags; effect 28 with no icon of its own shows icon 2129. Icons repeat once.
//   (The HUD also adds a few of its own: online and equipment warnings. Those are not here.)
// Poison, toxin, bleeding and curse, as the HUD's bars ("F20_state_abnormal_bar_0-3", FrpgMenuDlgResistGauge, kept up
// to date by main+0x515404 from PlayerGameData), four of each from PlayerGameData + kResist (0x590):
//   + 0x00 int: resistance left (the bar fills as it drops: 1 - left / max), + 0x10 float: time left of the ailment,
//   + 0x20 float: its whole time, + 0x30 byte: bits 0-3 "show the bar anyway", bit 4 "no build-up bars", + 0x34 int:
//   the resistance's maximum. A bar shows while the ailment lasts (time left / whole time), otherwise while the
//   resistance is below its maximum. The HUD's icons for the four: 6002, 6001, 6000, 6003.
// Both offsets are found in the code at start-up (Init), so they follow each build.
size_t g_sp_effect = 0, g_resist = 0;
constexpr uint32_t kEffectHidden = 0x800c0003;
constexpr int32_t kResistIcon[kMaxGauges] = {6002, 6001, 6000, 6003};

void UpdateEffects(uint8_t* player, uint8_t* pgd, const std::function<void(int, int32_t)>& put) {
    int n = 0;
    int32_t icons[kMaxEffects];
    const auto add = [&](int32_t icon) {
        if (icon < 0 || n >= kMaxEffects) return;
        for (int i = 0; i < n; i++)
            if (icons[i] == icon) return;
        icons[n++] = icon;
    };
    uint8_t* se = g_sp_effect ? Ptr(player, g_sp_effect) : nullptr;
    uint8_t* e = se ? Ptr(se, 8) : nullptr;
    for (int guard = 0; e && guard < 128 && Valid(e, 0x40); guard++) {
        const uint32_t flags = *At<uint32_t>(e, 0x14);
        const int32_t id = *At<int32_t>(e, 0x28);
        uint8_t* param = *At<uint8_t*>(e, 0x30);
        const int32_t icon = Valid(param, 4) ? *At<int32_t>(param, 0) : -1;
        const bool shown = (flags & kEffectHidden) == 0;
        if (shown || id == 1502) add(icon);
        if (shown && id == 28 && icon == -1) add(2129);
        e = *At<uint8_t*>(e, 0x38);
    }
    put(kEffectCount, n);
    for (int i = 0; i < n; i++) put(kEffect0 + i, icons[i]);

    int g = 0;
    if (g_resist && Valid(pgd, g_resist + 0x44)) {
        uint8_t* r = pgd + g_resist;
        const uint8_t bits = *At<uint8_t>(r, 0x30);
        for (int i = 0; i < kMaxGauges; i++) {
            const int32_t left = *At<int32_t>(r, 4 * i), max = *At<int32_t>(r, 0x34 + 4 * i);
            const float time = *At<float>(r, 0x10 + 4 * i), whole = *At<float>(r, 0x20 + 4 * i);
            int mode = -1;  // 0 build-up, 1 the ailment's time
            if (bits >> i & 1) mode = 0;
            else if (time > 0.f) mode = 1;
            else if (!(bits & 0x10) && left < max) mode = 0;
            if (mode < 0) continue;
            float frac = 0.f;
            if (mode == 1) frac = whole > 0.f ? time / whole : 0.f;
            else if (max > 0) frac = 1.f - float(left) / float(max);
            put(kGauge0 + 3 * g, kResistIcon[i]);
            put(kGauge0 + 3 * g + 1, mode);
            put(kGauge0 + 3 * g + 2, int32_t(std::clamp(frac, 0.f, 1.f) * 1000.f + 0.5f));
            g++;
        }
    }
    put(kGaugeCount, g);
}

void UpdateStatus(uint8_t* player, uint8_t* pgd) {
    if (!player || !pgd) {
        g_status_valid.store(false, std::memory_order_relaxed);
        g_status_player = nullptr;
        return;
    }
    const auto put = [](int f, int32_t v) { g_status[f].store(v, std::memory_order_relaxed); };
    const int32_t max_hp = *At<int32_t>(player, 0x38c), max_sp = *At<int32_t>(player, 0x39c);
    if (max_hp <= 0 || max_hp >= 100000 || max_sp <= 0 || max_sp >= 10000) {  // not a loaded character yet
        g_status_valid.store(false, std::memory_order_relaxed);
        return;
    }
    put(kHp, std::clamp(*At<int32_t>(player, 0x388), 0, max_hp));
    put(kMaxHp, max_hp);
    put(kSp, std::clamp(*At<int32_t>(player, 0x398), 0, max_sp));
    put(kMaxSp, max_sp);
    put(kSouls, std::clamp(*At<int32_t>(pgd, 0x94), 0, 999999999));
    put(kHumanity, std::clamp(*At<int32_t>(pgd, 0x84), 0, 99));
    const int32_t chr_type = *At<int32_t>(pgd, 0xa4);
    put(kChrType, chr_type);
    UpdateEquipment(pgd, put);
    UpdateEffects(player, pgd, put);
    if (chr_type != g_chr_type_logged) {
        g_chr_type_logged = chr_type;
        LOGI(kTag, "second screen: character form (ChrType) %d%s", chr_type,
             chr_type == 8 ? " (hollow)" : chr_type == 0 ? " (human)" : "");
    }
    if (player != g_status_player) {  // a character loaded: its low goods once in the log (Estus diagnostics)
        g_status_player = player;
        std::string list;
        int n = 0;
        ForEachItem(pgd, [&](uint8_t* e, int32_t i, bool key) {
            const int32_t id = *At<int32_t>(e, 4);
            if (*At<uint32_t>(e, 0) != 0x40000000 || id >= 400 || n++ >= 40) return;
            char b[48];
            snprintf(b, sizeof b, " %d x%d%s@%d", id, *At<int32_t>(e, 8), key ? "k" : "", i);
            list += b;
        });
        LOGI(kTag, "second screen: goods below 400 (id xqty, k = key items, @index):%s", list.c_str());
    }
    if (g_status_frame++ % 15 == 0) {
        // The flask is a key item (it can't be dropped): both parts of the inventory are searched.
        int32_t estus = -1, level = -1, seen = -1;
        ForEachItem(pgd, [&](uint8_t* e, int32_t, bool) {
            const int32_t id = *At<int32_t>(e, 4);
            if (*At<uint32_t>(e, 0) != 0x40000000 || id < 200 || id > 215 || estus >= 0) return;
            const int32_t qty = *At<int32_t>(e, 8);
            level = (id - 200) / 2;
            estus = (id & 1) ? qty : 0;
            seen = id * 100 + std::min(qty, 99);
        });
        put(kEstus, estus);
        put(kEstusLevel, level);
        if (seen != g_estus_logged) {  // to check the id layout on a device: one line per change
            g_estus_logged = seen;
            if (seen >= 0) LOGI(kTag, "second screen: Estus Flask entry id %d, quantity %d", seen / 100, seen % 100);
        }
    }
    g_status_valid.store(true, std::memory_order_release);
}
}  // namespace

bool GetStatus(PlayerStatus* out) {
    if (!g_status_valid.load(std::memory_order_acquire)) return false;
    const auto get = [](int f) { return g_status[f].load(std::memory_order_relaxed); };
    out->hp = get(kHp);
    out->max_hp = get(kMaxHp);
    out->sp = get(kSp);
    out->max_sp = get(kMaxSp);
    out->souls = get(kSouls);
    out->humanity = get(kHumanity);
    out->estus = get(kEstus);
    out->estus_level = get(kEstusLevel);
    out->chr_type = get(kChrType);
    out->left_weapon = get(kLeft);
    out->right_weapon = get(kRight);
    out->item = get(kItem);
    out->item_count = get(kItemCount);
    out->spell = get(kSpell);
    out->spell_uses = get(kSpellUses);
    out->effect_count = std::clamp(get(kEffectCount), 0, int32_t(kMaxEffects));
    for (int i = 0; i < out->effect_count; i++) out->effects[i] = get(kEffect0 + i);
    out->gauge_count = std::clamp(get(kGaugeCount), 0, int32_t(kMaxGauges));
    for (int i = 0; i < out->gauge_count; i++) {
        out->gauges[i].icon = get(kGauge0 + 3 * i);
        out->gauges[i].mode = get(kGauge0 + 3 * i + 1);
        out->gauges[i].permille = get(kGauge0 + 3 * i + 2);
    }
    return true;
}

const char* const kKeys[kToggles] = {"cheat_inf_hp",     "cheat_inf_stamina", "cheat_items_kept", "cheat_inf_spells",
                                     "cheat_durability", "cheat_humanity99",  "cheat_keep_souls"};

// The two offsets of the status effects (UpdateEffects), from the code that reads them:
//   the walk over the player's effects for the HUD (1.0.0 main+0x33ed3c):
//     stp x20, x19, [sp, #-0x20]! / stp x29, x30, [sp, #0x10] / add x29, sp, #0x10 / mov x19, x1 / cbz x19 /
//     ldr x20, [x0, #8] / cbz x20 / mov x0, x20 / mov x1, x19 / bl / ldr x20, [x20, #0x38]
//   reached by a tail call `b` right after `ldr x0, [x19, #kSpEffect]` (x19: the player);
//   the resistance bars' update (main+0x515440): ldr s0, [x8, #kResist] / scvtf s0, s0 /
//     ldrb w9, [x8, #kResist + 0x30] / str / ldr s0, [x8, #kResist + 4].
static void FindEffectOffsets(const uint32_t* t, size_t n) {
    g_sp_effect = g_resist = 0;
    size_t walker = 0;
    for (size_t i = 0; i + 12 < n && !walker; i++)
        if (t[i] == 0xa9be4ff4 && t[i + 1] == 0xa9017bfd && t[i + 2] == 0x910043fd && t[i + 3] == 0xaa0103f3 &&
            (t[i + 4] & 0xff00001f) == 0xb4000013 && t[i + 5] == 0xf9400414 && (t[i + 6] & 0xff00001f) == 0xb4000014 &&
            t[i + 7] == 0xaa1403e0 && t[i + 8] == 0xaa1303e1 && (t[i + 9] >> 26) == 0x25 && t[i + 10] == 0xf9401e94)
            walker = i;
    if (walker) {
        for (size_t j = 8; j < n && !g_sp_effect; j++) {
            if ((t[j] >> 26) != 0x05) continue;  // b
            int64_t off = t[j] & 0x3ffffff;
            if (off & 0x2000000) off -= 0x4000000;
            if (int64_t(j) + off != int64_t(walker)) continue;
            for (size_t k = 1; k <= 8; k++)
                if ((t[j - k] & 0xffc003ff) == 0xf9400260) {  // ldr x0, [x19, #imm]
                    g_sp_effect = ((t[j - k] >> 10) & 0xfff) * 8;
                    break;
                }
        }
    }
    for (size_t i = 0; i + 5 < n && !g_resist; i++) {
        const uint32_t w = t[i];
        if ((w & 0xffc003ff) != 0xbd400100 || t[i + 1] != 0x5e21d800 || (t[i + 2] & 0xffc003ff) != 0x39400109 ||
            (t[i + 4] & 0xffc003ff) != 0xbd400100)
            continue;
        const size_t r = ((w >> 10) & 0xfff) * 4;
        if (((t[i + 2] >> 10) & 0xfff) == r + 0x30 && ((t[i + 4] >> 10) & 0xfff) * 4 == r + 4) g_resist = r;
    }
    LOGI(kTag, "second screen: status effects at player + 0x%zx, ailment bars at PlayerGameData + 0x%zx%s",
         g_sp_effect, g_resist, g_sp_effect && g_resist ? "" : " (0: not found, not shown)");
}

bool Init() {
    const Runtime& rt = GetRuntime();
    g_b = nullptr;
    for (const Build& b : kBuilds)
        if (rt.main_nso.build_id_hex.rfind(b.id, 0) == 0) {
            g_base = rt.main.base();
            const auto word = [&](uint64_t a) {
                return rt.main.Contains(g_base + a) ? *reinterpret_cast<const uint32_t*>(g_base + a) : 0u;
            };
            const auto got = [&](uint64_t a) { return *reinterpret_cast<const uint64_t*>(g_base + a); };
            if (got(b.wcm_got) != g_base + b.wcm_var || got(b.dbg_got) != g_base + b.dbg_var ||
                word(b.egd_code) != kLdrPlayerGameData || word(b.egd_code + 4) != b.egd_word) {
                LOGW(kTag, "built-in cheats: the game's code is not as expected (build %s): off", b.id);
                return false;
            }
            g_b = &b;
            LOGI(kTag, "built-in cheats available (build %s)", b.id);
            FindEffectOffsets(reinterpret_cast<const uint32_t*>(g_base + rt.main_nso.text.mem_offset),
                              rt.main_nso.text.size / 4);
            return true;
        }
    LOGI(kTag, "built-in cheats: not available for this game build");
    return false;
}

bool Supported() { return g_b != nullptr; }

void Set(int t, bool on) {
    if (t < 0 || t >= kToggles) return;
    const uint32_t bit = 1u << t;
    const uint32_t old = on ? g_on.fetch_or(bit) : g_on.fetch_and(~bit);
    if (bool(old & bit) != on && g_b) LOGI(kTag, "built-in cheat %s %s", kKeys[t], on ? "on" : "off");
}
bool Get(int t) { return t >= 0 && t < kToggles && (g_on.load() >> t & 1); }
void ItemsTo99() {
    g_items99 = true;
    if (dsr::cheats::Master()) dsr::trophies::NoteCheatAction();
}
void AddSouls(int souls) {
    g_add_souls += souls;
    if (dsr::cheats::Master()) dsr::trophies::NoteCheatAction();
}
void SetHumanity(int humanity) {
    g_set_humanity = std::clamp(humanity, 0, 99);
    if (dsr::cheats::Master()) dsr::trophies::NoteCheatAction();
}

void Tick() {
    hud::Tick();  // the second screen's HUD hiding, applied on the game's thread
    if (!g_b) return;
    // The Cheats tab's switch off: every switch acts as off (their flags cleared once), one-off actions dropped.
    const bool master = dsr::cheats::Master();
    if (!master) {
        g_items99 = false;
        g_add_souls = 0;
        g_set_humanity = -1;
    }
    const uint32_t on = master ? g_on.load(std::memory_order_relaxed) : 0;
    uint8_t* flags = Flags();
    // Global debug flags: set while on, cleared once when turned off.
    auto flag = [&](int t, size_t off) {
        const bool want = on >> t & 1;
        if (want) flags[off] = 1;
        else if (g_applied >> t & 1) flags[off] = 0;
    };
    flag(kInfiniteHp, 0);       // player no dead
    flag(kItemsKept, 4);        // no arrow consume
    flag(kInfiniteSpells, 5);   // no spell-use consume

    uint8_t* wcm = Global(g_b->wcm_var);
    uint8_t* player = wcm && Valid(wcm, 0x68) ? Ptr(wcm, 0x60) : nullptr;
    if (player && !Valid(player, 0x510)) player = nullptr;
    uint8_t* pgd = player ? Ptr(player, 0x508) : nullptr;
    if (pgd && !Valid(pgd, 0x2c0)) pgd = nullptr;
    if (player != g_last_player) {
        g_last_player = player;
        g_worn.clear();
    }
    UpdateStatus(player, pgd);  // before any switch changes them: the second screen shows the game's own numbers
    if (player) {
        int32_t& hp = *At<int32_t>(player, 0x388);
        const int32_t max_hp = *At<int32_t>(player, 0x38c);
        if ((on >> kInfiniteHp & 1) && hp > 0 && max_hp > 0 && max_hp < 100000) hp = max_hp;
        int32_t& sp = *At<int32_t>(player, 0x398);
        const int32_t max_sp = *At<int32_t>(player, 0x39c);
        if ((on >> kInfiniteStamina & 1) && max_sp > 0 && max_sp < 10000) sp = max_sp;
        uint8_t& goods = *At<uint8_t>(player, 0x4b3);
        if (on >> kItemsKept & 1) goods |= 1;
        else if (g_applied >> kItemsKept & 1) goods &= uint8_t(~1);
    }
    if (pgd) {
        int32_t& humanity = *At<int32_t>(pgd, 0x84);
        int32_t& souls = *At<int32_t>(pgd, 0x94);
        if (on >> kHumanity99 & 1) humanity = 99;
        if (const int h = g_set_humanity.exchange(-1); h >= 0) {
            humanity = h;
            LOGI(kTag, "built-in cheat: humanity set to %d", h);
        }
        if (const int add = g_add_souls.exchange(0)) {
            souls = int32_t(std::min<int64_t>(int64_t(souls) + add, 999999999));
            LOGI(kTag, "built-in cheat: %d souls added (%d now)", add, souls);
        }
        // No soul loss on death: what the player had while alive comes back once alive again after a death.
        const bool dead = player && *At<int32_t>(player, 0x388) <= 0;
        if (on >> kKeepSouls & 1) {
            if (dead) {
                g_was_dead = true;
            } else if (player) {
                if (g_was_dead && g_alive_souls >= 0 && (souls < g_alive_souls || humanity < g_alive_humanity)) {
                    LOGI(kTag, "built-in cheat: souls (%d) and humanity (%d) given back after a death", g_alive_souls,
                         g_alive_humanity);
                    souls = std::max(souls, g_alive_souls);
                    humanity = std::max(humanity, g_alive_humanity);
                }
                g_was_dead = false;
                g_alive_souls = souls;
                g_alive_humanity = humanity;
            }
        } else {
            g_was_dead = false;
            g_alive_souls = g_alive_humanity = -1;
        }
        if (g_items99.exchange(false)) {
            int n = 0;
            ForEachItem(pgd, [&](uint8_t* e, int32_t, bool key) {
                const int32_t id = *At<int32_t>(e, 4);
                // Consumables and materials: goods below the key items, past the soapstones, signs and Estus
                // (ids under 216) and before keys and spells (2000 and up).
                if (key || *At<uint32_t>(e, 0) != 0x40000000 || id < 216 || id >= 2000) return;
                int32_t& qty = *At<int32_t>(e, 8);
                if (qty < 99) {
                    qty = 99;
                    n++;
                }
            });
            LOGI(kTag, "built-in cheat: %d kinds of consumables and materials set to 99", n);
        }
        if (on >> kNoDurabilityLoss & 1) {
            ForEachItem(pgd, [&](uint8_t* e, int32_t i, bool) {
                const uint32_t type = *At<uint32_t>(e, 0);
                if (type == 0x40000000) return;  // goods have no durability
                const int32_t id = *At<int32_t>(e, 4);
                int32_t& dur = *At<int32_t>(e, 0x14);
                auto it = g_worn.find(i);
                if (it == g_worn.end() || it->second.id != id) {
                    g_worn[i] = Worn{id, dur};
                } else if (dur < it->second.best) {
                    dur = it->second.best;  // worn: back to the highest seen (a repair raises it)
                } else {
                    it->second.best = dur;
                }
            });
        } else {
            g_worn.clear();
        }
    }
    g_applied = on;
}

}  // namespace dsr::cheats::builtin
