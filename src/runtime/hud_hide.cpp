// Hiding the game's HUD (see hud_hide.h).
//
// The HUD is a set of menu dialogs (FrpgMenuDlg* classes): FrpgMenuDlgPCGauge (HP / stamina gauges and the
// humanity counter), FrpgMenuDlgFEGetSoul (the souls counter), FrpgMenuDlgFEPlayerState (the equipped item slots)
// and FrpgMenuDlgFECondition (status build-up bars). Every dialog class shares the base dialog's draw method at
// vtable slot 19 (1.0.0: main+0x9a6260; it returns at once when the dialog's "shown" byte +0xdc is clear) and has
// an empty method (a lone `ret`, main+0x9ab690) at slot 25. Hiding a dialog = its vtable's slot 19 pointing at the
// empty method; showing = the draw method again. The vtables are in the writable data segment: a pointer store,
// no code patch, reversible at any time. Its update (slot 17) still runs, so nothing in the game's state changes.
//
// The vtables are found by code, so every build works: each class registers its name with the game's type system
// (adrp / add of the "\0FrpgMenuDlg...\0" string), just after loading its type object's vtable through the GOT
// (adrp x8 / ldr x8, [x8, #...]); the type's slot 15 creates the dialog, and the dialog's own vtable is the GOT
// pointer that the create function (or the constructor it calls) stores into the new object. A candidate is only
// taken when its slot 19 is the draw method every dialog shares and its slot 25 is a `ret`.
#include "runtime/hud_hide.h"

#include <atomic>
#include <cstring>
#include <map>
#include <vector>

#include "common/log.h"
#include "loader/nso.h"

namespace dsr {
namespace hud {
namespace {
constexpr const char* kTag = "hud";
constexpr int kDrawSlot = 19, kEmptySlot = 25, kCreateSlot = 15;
constexpr uint32_t kRet = 0xD65F03C0;

struct Dialog {
    const char* name;
    int level;  // hidden from this level up
    uint64_t* slot = nullptr;  // the vtable's draw slot
};
Dialog g_dialogs[] = {
    {"FrpgMenuDlgPCGauge", kCompanion},
    {"FrpgMenuDlgFEGetSoul", kCompanion},
    {"FrpgMenuDlgFEPlayerState", kAll},
    {"FrpgMenuDlgFECondition", kAll},
};
uint64_t g_draw = 0, g_empty = 0;  // the shared draw method and the empty method (absolute)
std::atomic<int> g_level{kShown};
bool g_ready = false;

struct Image {
    uintptr_t base;
    uintptr_t text_lo, text_hi, ro_lo, ro_hi, data_lo, data_hi;
    bool InText(uint64_t a) const { return a >= text_lo && a < text_hi && (a & 3) == 0; }
    bool InData(uint64_t a) const { return a >= data_lo && a + 8 <= data_hi; }
    bool Readable(uint64_t a) const { return (a >= text_lo && a + 8 <= data_hi); }
    uint32_t Insn(uint64_t a) const { return *reinterpret_cast<const uint32_t*>(a); }
    uint64_t Ptr(uint64_t a) const { return Readable(a) ? *reinterpret_cast<const uint64_t*>(a) : 0; }
};

int64_t AdrpPage(uint64_t pc, uint32_t w) {
    int64_t imm = int64_t(((w >> 5) & 0x7FFFF) << 2 | ((w >> 29) & 3));
    if (imm & (1 << 20)) imm -= (1 << 21);
    return int64_t(pc & ~uint64_t(0xFFF)) + imm * 4096;
}
bool IsAdrp(uint32_t w) { return (w & 0x9F000000) == 0x90000000; }

// GOT loads "adrp xN, page / ldr xN, [xN, #imm]" in [lo, hi): the loaded pointers, in code order.
std::vector<uint64_t> GotLoads(const Image& im, uint64_t lo, uint64_t hi) {
    std::vector<uint64_t> out;
    int64_t page[32];
    bool have[32] = {};
    for (uint64_t pc = lo; pc < hi && im.InText(pc); pc += 4) {
        const uint32_t w = im.Insn(pc);
        if (IsAdrp(w)) {
            page[w & 31] = AdrpPage(pc, w);
            have[w & 31] = true;
        } else if ((w & 0xFFC00000) == 0xF9400000) {  // ldr xt, [xn, #imm*8]
            const int rn = (w >> 5) & 31;
            if (rn < 31 && have[rn]) {
                const uint64_t slot = uint64_t(page[rn]) + ((w >> 10) & 0xFFF) * 8;
                if (im.InData(slot)) out.push_back(im.Ptr(slot));
                have[rn] = false;
            }
        }
    }
    return out;
}

// A dialog vtable: slot 19 is the shared draw method (once known) and slot 25 a lone `ret`.
bool LooksLikeVtable(const Image& im, uint64_t vt) {
    if (!im.InData(vt) || !im.InData(vt + 0x10 + 8 * kEmptySlot)) return false;
    const uint64_t draw = im.Ptr(vt + 0x10 + 8 * kDrawSlot), empty = im.Ptr(vt + 0x10 + 8 * kEmptySlot);
    if (!im.InText(draw) || !im.InText(empty) || im.Insn(empty) != kRet) return false;
    return g_draw == 0 || draw == g_draw || draw == g_empty;
}

// The dialog's vtable stored by its create function (or by a constructor it calls).
uint64_t FindVtable(const Image& im, uint64_t create) {
    for (uint64_t v : GotLoads(im, create, create + 4 * 200))
        if (LooksLikeVtable(im, v)) return v;
    int calls = 0;
    for (uint64_t pc = create; pc < create + 4 * 200 && calls < 12 && im.InText(pc); pc += 4) {
        const uint32_t w = im.Insn(pc);
        if ((w & 0xFC000000) != 0x94000000) continue;  // bl
        int64_t imm = int64_t(w & 0x03FFFFFF);
        if (imm & (1 << 25)) imm -= (1 << 26);
        const uint64_t target = pc + uint64_t(imm * 4);
        calls++;
        if (!im.InText(target)) continue;
        for (uint64_t v : GotLoads(im, target, target + 4 * 48))
            if (LooksLikeVtable(im, v)) return v;
    }
    return 0;
}
}  // namespace

void Init(uintptr_t base, const loader::NsoImage& nso) {
    Image im{base,
             base + nso.text.mem_offset, base + nso.text.mem_offset + nso.text.size,
             base + nso.rodata.mem_offset, base + nso.rodata.mem_offset + nso.rodata.size,
             base + nso.data.mem_offset, base + nso.data.mem_offset + nso.data.size};
    // 1. The class names in .rodata.
    std::map<uint64_t, Dialog*> by_string;
    for (Dialog& d : g_dialogs) {
        std::string needle(1, '\0');
        needle += d.name;
        needle.push_back('\0');
        const char* lo = reinterpret_cast<const char*>(im.ro_lo);
        const size_t len = size_t(im.ro_hi - im.ro_lo);
        const void* hit = memmem(lo, len, needle.data(), needle.size());
        if (hit) by_string[uint64_t(reinterpret_cast<uintptr_t>(hit)) + 1] = &d;
        else LOGW(kTag, "HUD hiding: %s not found", d.name);
    }
    // 2. One pass over .text for "adrp / add" pairs that address one of them: the type registrations.
    std::map<Dialog*, uint64_t> reg;
    for (uint64_t pc = im.text_lo; pc + 4 < im.text_hi; pc += 4) {
        const uint32_t w = im.Insn(pc);
        if (!IsAdrp(w)) continue;
        const int64_t page = AdrpPage(pc, w);
        if (page < int64_t(im.ro_lo & ~uint64_t(0xFFF)) || page >= int64_t(im.ro_hi)) continue;
        const int rd = w & 31;
        for (uint64_t q = pc + 4; q < pc + 4 * 8 && q < im.text_hi; q += 4) {
            const uint32_t a = im.Insn(q);
            if ((a & 0xFF800000) != 0x91000000 || int((a >> 5) & 31) != rd) continue;  // add xd, xn, #imm
            const uint64_t target = uint64_t(page) + (((a >> 22) & 1) ? ((a >> 10) & 0xFFF) << 12 : (a >> 10) & 0xFFF);
            auto it = by_string.find(target);
            if (it != by_string.end() && !reg.count(it->second)) reg[it->second] = pc;
            break;
        }
    }
    // 3. Type object -> create -> vtable. The PC gauge first: its draw slot becomes the reference.
    int found = 0;
    for (Dialog& d : g_dialogs) {
        auto it = reg.find(&d);
        if (it == reg.end()) {
            LOGW(kTag, "HUD hiding: %s's registration not found", d.name);
            continue;
        }
        uint64_t vt = 0;
        for (uint64_t type_vt : GotLoads(im, it->second - 4 * 16, it->second)) {
            const uint64_t create = im.Ptr(type_vt + 0x10 + 8 * kCreateSlot);
            if (!im.InData(type_vt) || !im.InText(create)) continue;
            vt = FindVtable(im, create);
            if (vt) break;
        }
        if (!vt) {
            LOGW(kTag, "HUD hiding: %s's vtable not found", d.name);
            continue;
        }
        if (!g_draw) {
            g_draw = im.Ptr(vt + 0x10 + 8 * kDrawSlot);
            g_empty = im.Ptr(vt + 0x10 + 8 * kEmptySlot);
        }
        d.slot = reinterpret_cast<uint64_t*>(vt + 0x10 + 8 * kDrawSlot);
        found++;
        LOGI(kTag, "HUD hiding: %s vtable main+0x%llx", d.name, (unsigned long long)(vt - base));
    }
    g_ready = found > 0;
    if (g_ready)
        LOGI(kTag, "HUD hiding ready (%d of 4 dialogs; draw main+0x%llx, empty main+0x%llx)", found,
             (unsigned long long)(g_draw - base), (unsigned long long)(g_empty - base));
    SetLevel(g_level.load());
}

void SetLevel(int level) {
    const int old = g_level.exchange(level);
    if (!g_ready) return;
    for (Dialog& d : g_dialogs) {
        if (!d.slot) continue;
        const uint64_t want = level >= d.level ? g_empty : g_draw;
        __atomic_store_n(d.slot, want, __ATOMIC_RELEASE);
    }
    if (old != level) LOGI(kTag, "game HUD: %s", level >= kAll ? "hidden" : level >= kCompanion ? "gauges and souls hidden" : "shown");
}

}  // namespace hud
}  // namespace dsr
