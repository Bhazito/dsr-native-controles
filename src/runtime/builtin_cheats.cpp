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
#include "hle/input.h"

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
       kSpell, kSpellUses, kStatusFields };
int32_t g_chr_type_logged = -1000;
std::atomic<int32_t> g_status[kStatusFields];
std::atomic<bool> g_status_valid{false};
uint32_t g_status_frame = 0;
int32_t g_estus_logged = -2;
uint8_t* g_status_player = nullptr;  // the Estus entry last logged (id * 100 + drinks), to log each change once

// ---- equipment (second screen) ------------------------------------------------------------------------------
//
// EquipGameData (pgd + g_b->egd), as read by the game's HUD (1.0.0: the gear check at 0x4daea8; its helpers
// 0x2527f8 and 0x251a58): +0x24 the inventory index of each of 20 slots (0 left 1, 1 right 1, 2 left 2, 3 right 2,
// 4-7 arrows and bolts, 8-11 armour, 12 -, 13-14 rings, 15-19 quick items); +0x8c / +0x90 which left / right weapon
// is in use (0 or 1: slot 2x / 2x + 1); +0xa4 the same 20 slots as item (param) ids, -1 empty.
//
// Which quick item and which spell are selected is not known from the code yet: it is learnt from the player's
// D-pad. After a press of down (quick item) or up (spell), a small value in the player's data that had been
// steady and changes within half a second votes for its offset; a change with no press votes against. Two clean
// votes and a clear lead decide it, logged as "second screen: learnt ... at PlayerGameData + 0x..." (to be made
// fixed offsets once confirmed on a device).
constexpr size_t kScan = 0x1000;      // bytes of PlayerGameData watched
constexpr int kWords = kScan / 4;
constexpr uint32_t kWindow = 24;      // ticks after a press in which its change is looked for
constexpr uint32_t kSteady = 30;      // ticks a value must have been unchanged before the press
struct Learner {
    const char* what;
    int32_t lo, hi;                   // the value's range (an index, or a spell id)
    bool spell_id;                    // values must be spell ids (Magic: 3000-5999, multiples of 10)
    int16_t votes[kWords] = {};
    int learnt = -1;                  // word index
    uint32_t pressed_at = 0;          // tick of the last press (0: none pending)
    int32_t before[kWords];
    uint32_t steady_before[kWords];
    bool Fits(int32_t v) const { return v >= lo && v <= hi && (!spell_id || v % 10 == 0); }
};
Learner g_learn[3] = {{"quick item selection", 0, 4, false}, {"spell selection", 0, 11, false},
                      {"selected spell id", 3000, 5999, true}};
int32_t g_words[kWords];
uint32_t g_changed[kWords];           // tick of each word's last change
uint32_t g_tick = 0;
uint8_t* g_words_of = nullptr;        // the PlayerGameData the words are from
uint64_t g_last_buttons = 0;

void Learn(uint8_t* pgd) {
    g_tick++;
    if (!Valid(pgd, kScan)) return;
    const int32_t* now = At<int32_t>(pgd, 0);
    if (pgd != g_words_of) {  // another character: start over
        g_words_of = pgd;
        memcpy(g_words, now, kScan);
        for (int i = 0; i < kWords; i++) g_changed[i] = g_tick;
        for (Learner& l : g_learn) l.pressed_at = 0;
        return;
    }
    const uint64_t buttons = dsr::input::GetPad(nullptr).buttons;
    const uint64_t down = buttons & ~g_last_buttons;
    g_last_buttons = buttons;
    const auto press = [&](Learner& l) {
        if (l.learnt >= 0) return;
        l.pressed_at = g_tick;
        memcpy(l.before, g_words, kScan);
        memcpy(l.steady_before, g_changed, sizeof g_changed);
    };
    if (down & dsr::input::kDown) press(g_learn[0]);
    if (down & dsr::input::kUp) {
        press(g_learn[1]);
        press(g_learn[2]);
    }
    for (int i = 0; i < kWords; i++) {
        if (now[i] == g_words[i]) continue;
        // A change: against every learner with no press pending (it moves on its own).
        for (Learner& l : g_learn)
            if (l.learnt < 0 && l.votes[i] > 0 && (l.pressed_at == 0 || g_tick - l.pressed_at > kWindow))
                l.votes[i]--;
        g_words[i] = now[i];
        g_changed[i] = g_tick;
    }
    for (Learner& l : g_learn) {
        if (l.learnt >= 0 || l.pressed_at == 0 || g_tick - l.pressed_at < kWindow) continue;
        for (int i = 0; i < kWords; i++) {
            const int32_t a = l.before[i], b = g_words[i];
            if (a != b && l.Fits(a) && l.Fits(b) && l.pressed_at - l.steady_before[i] >= kSteady)
                l.votes[i] = int16_t(std::min(l.votes[i] + 2, 1000));
        }
        l.pressed_at = 0;
        int best = -1, second = 0;
        for (int i = 0; i < kWords; i++) {
            if (best < 0 || l.votes[i] > l.votes[best]) {
                if (best >= 0) second = std::max(second, int(l.votes[best]));
                best = i;
            } else {
                second = std::max(second, int(l.votes[i]));
            }
        }
        if (best >= 0 && l.votes[best] >= 4 && l.votes[best] >= 2 * second) {
            l.learnt = best;
            LOGI(kTag, "second screen: learnt the %s at PlayerGameData + 0x%x (votes %d, next %d)", l.what, best * 4,
                 l.votes[best], second);
        }
    }
}

// The 12 attunement entries (spell id, uses left): looked for in the watched part of PlayerGameData, as 12 pairs
// with at least one spell and only spells or -1 / 0 elsewhere.
int g_attune = -2;  // word index; -1 none found, -2 not looked for yet
uint32_t g_attune_at = 0;
bool SpellId(int32_t v) { return v >= 3000 && v <= 5999 && v % 10 == 0; }
int FindAttunement(const int32_t* w) {
    for (int i = 0; i + 24 <= kWords; i++) {
        int spells = 0;
        bool ok = true;
        for (int k = 0; k < 12 && ok; k++) {
            const int32_t id = w[i + 2 * k], uses = w[i + 2 * k + 1];
            if (SpellId(id) && uses >= 0 && uses <= 99) spells++;
            else if (!((id == -1 || id == 0) && (uses == 0 || uses == -1))) ok = false;
        }
        if (ok && spells > 0) return i;
    }
    return -1;
}

void UpdateEquipment(uint8_t* pgd, const std::function<void(int, int32_t)>& put) {
    uint8_t* egd = pgd + g_b->egd;
    put(kLeft, -1);
    put(kRight, -1);
    put(kItem, -1);
    put(kItemCount, -1);
    put(kSpell, -1);
    put(kSpellUses, -1);
    if (!Valid(egd, 0x100)) return;
    const auto slot_id = [&](int slot) { return *At<int32_t>(egd, 0xa4 + 4 * slot); };
    const int32_t l = *At<int32_t>(egd, 0x8c), r = *At<int32_t>(egd, 0x90);
    if (l == 0 || l == 1) put(kLeft, slot_id(2 * l));
    if (r == 0 || r == 1) put(kRight, slot_id(2 * r + 1));

    Learn(pgd);
    const int32_t* w = At<int32_t>(pgd, 0);
    const bool whole = Valid(pgd, kScan);

    // Quick item: the learnt selection, or else the first one equipped (as after loading).
    int sel = -1;
    if (whole && g_learn[0].learnt >= 0) {
        int32_t v = w[g_learn[0].learnt];
        if (v >= 0 && v <= 4) sel = v;
    }
    if (sel < 0 || slot_id(15 + sel) < 0)
        for (int k = 0; k < 5 && sel < 0; k++)
            if (slot_id(15 + k) >= 0) sel = k;
    if (sel >= 0 && slot_id(15 + sel) >= 0) {
        put(kItem, slot_id(15 + sel));
        // Its count: the inventory entry the slot points at.
        const int32_t index = *At<int32_t>(egd, 0x24 + 4 * (15 + sel));
        int32_t count = -1;
        ForEachItem(pgd, [&](uint8_t* e, int32_t i, bool) {
            if (i == index) count = *At<int32_t>(e, 8);
        });
        put(kItemCount, count);
    }

    // Spell: the attunement list, then the learnt id or index (else the first attuned spell).
    if (!whole) return;
    if (g_attune == -2 || (g_attune < 0 && g_tick - g_attune_at > 120)) {
        g_attune_at = g_tick;
        const int found = FindAttunement(w);
        if (found != g_attune && found >= 0)
            LOGI(kTag, "second screen: attunement list at PlayerGameData + 0x%x", found * 4);
        g_attune = found;
    }
    int32_t spell = -1, uses = -1;
    if (g_learn[2].learnt >= 0 && SpellId(w[g_learn[2].learnt])) spell = w[g_learn[2].learnt];
    if (g_attune >= 0) {
        int idx = -1;
        if (g_learn[1].learnt >= 0) {
            int32_t v = w[g_learn[1].learnt];
            if (v >= 0 && v < 12) idx = v;
        }
        for (int k = 0; k < 12; k++) {
            const int32_t id = w[g_attune + 2 * k];
            if (!SpellId(id)) continue;
            if ((spell >= 0 && id == spell) || (spell < 0 && (idx == k || idx < 0))) {
                spell = id;
                uses = w[g_attune + 2 * k + 1];
                break;
            }
        }
    }
    put(kSpell, spell);
    put(kSpellUses, uses);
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
    return true;
}

const char* const kKeys[kToggles] = {"cheat_inf_hp",     "cheat_inf_stamina", "cheat_items_kept", "cheat_inf_spells",
                                     "cheat_durability", "cheat_humanity99",  "cheat_keep_souls"};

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
