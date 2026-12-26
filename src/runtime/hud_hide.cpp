// The game's HUD and screens for the second screen (see hud_hide.h).
//
// How the HUD is built (1.0.0 addresses; everything is found by code at run time):
//   The HUD is one menu dialog, FrpgMenuDlgPCGauge (layout "F20-00"), created by name like every dialog. Its
//   layout holds the HP / stamina gauge pieces as objects (bar_0_hp ... HP_endbar, SP_startbar, bar_BG_0 ...) and
//   child dialogs for the rest: "F20-02" FEPlayerState (the humanity counter: ring_BG, humanNum_00-19,
//   icon_stone), "soul_param" FEGetSoul (souls), "F20-00_magic/_item/_arms_l/_arms_r/_arrow_l/_arrow_r"
//   FeShortcut (equipped slots), "F20_state_abnormal" FECondition (status build-up), and also the boss and enemy
//   gauges, the lock-on cursor, the area name and messages. So hiding the PCGauge dialog hides everything (the
//   first version did that); the pieces are hidden one by one instead.
//   A dialog keeps its children in an array at +0x18 (count at +0x20); a child's name is the UTF-16 string at
//   **(child + 0x30) (main+0x9aa920 looks children up by it). Every dialog and layout object draws through vtable
//   slot 19 (dialogs main+0x9a6260, objects main+0x9ac4c4; a parent calls child->vtable[19](child, parent)).
//   A piece is hidden by pointing that one object at a copy of its vtable whose slot 19 is an empty function
//   (`ret`), and shown by pointing it back. The classes' own vtables are never changed, so boss / enemy gauges
//   that use the same gauge classes are not affected. Updates still run: nothing in the game's state changes.
//
// Finding the live HUD and the screen in use: a dialog's slot 17 is its per-frame update (s0 = frame time). For
// FrpgMenuDlgPCGauge, FrpgMenuDlgNowLoading (loading screens) and FrpgMenuDlgTitle (title screen), slot 17 in the
// class vtable is pointed at a small generated stub that records `this` and counts the call, then jumps to the
// original update (x16 / x17 only, the call scratch registers). The counters tell which of them is running.
//
// Finding the vtables: each class registers its name with the game's type system (adrp / add of the
// "\0FrpgMenuDlg...\0" string) just after loading its type object's vtable through the GOT; the type's slot 15
// creates the dialog, and the dialog's own vtable is the GOT pointer the create function (or a constructor it
// calls) stores into the new object; taken only when its slot 19 is the draw method dialogs share and its slot 25
// a `ret`.
#include "runtime/hud_hide.h"

#include <sys/mman.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <vector>

#include "common/log.h"
#include "hle/os/heap.h"
#include "loader/nso.h"

namespace dsr {
namespace hud {
namespace {
constexpr const char* kTag = "hud";
constexpr int kUpdateSlot = 17, kDrawSlot = 19, kEmptySlot = 25, kCreateSlot = 15;
constexpr uint32_t kRet = 0xD65F03C0;

// What one call of a dialog's update leaves behind (written by guest code through the stub).
struct Probe {
    volatile uint64_t self;
    volatile uint64_t count;
};
enum { kProbeGauge, kProbeLoading, kProbeTitle, kDialogs, kProbePressStart = kDialogs, kProbes };
const char* const kProbeClass[kDialogs] = {"FrpgMenuDlgPCGauge", "FrpgMenuDlgNowLoading", "FrpgMenuDlgTitle"};
Probe g_probe[kProbes];

uint64_t g_draw = 0;  // the dialogs' shared draw method
uint64_t g_ret = 0;   // our own `ret`, for vtable copies
std::atomic<int> g_level{kShown};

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
    int64_t page[32] = {};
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

uint64_t Slot(uint64_t vt, int k) { return vt + 0x10 + 8 * uint64_t(k); }

// A dialog vtable: slot 25 is a lone `ret`, and (unless `own_draw`) slot 19 is the draw method dialogs share.
bool LooksLikeVtable(const Image& im, uint64_t vt, bool own_draw) {
    if (!im.InData(vt) || !im.InData(Slot(vt, kEmptySlot))) return false;
    const uint64_t draw = im.Ptr(Slot(vt, kDrawSlot)), empty = im.Ptr(Slot(vt, kEmptySlot));
    if (!im.InText(draw) || !im.InText(empty) || im.Insn(empty) != kRet) return false;
    return own_draw || g_draw == 0 || draw == g_draw;
}

// Vtables stored into an object in one function (from `fn` to its first `ret`): "adrp xA / ldr xA, [xA, #got] /
// ... / add xA, xA, #0x10 / str xA, [xB]". In code order: a constructor stores its base class's vtable first and
// its own last.
std::vector<uint64_t> VtableStores(const Image& im, uint64_t fn, int max_insns) {
    std::vector<uint64_t> out;
    int64_t page[32] = {};
    bool have[32] = {};
    uint64_t loaded[32] = {};
    bool plus16[32] = {};
    for (uint64_t pc = fn; pc < fn + 4 * uint64_t(max_insns) && im.InText(pc); pc += 4) {
        const uint32_t w = im.Insn(pc);
        if (w == kRet) break;
        if (IsAdrp(w)) {
            page[w & 31] = AdrpPage(pc, w);
            have[w & 31] = true;
            loaded[w & 31] = 0;
        } else if ((w & 0xFFC00000) == 0xF9400000) {  // ldr xt, [xn, #imm*8]
            const int rn = (w >> 5) & 31, rt = w & 31;
            if (rn < 31 && have[rn]) {
                const uint64_t slot = uint64_t(page[rn]) + ((w >> 10) & 0xFFF) * 8;
                loaded[rt] = im.InData(slot) ? im.Ptr(slot) : 0;
                plus16[rt] = false;
                have[rn] = false;
            }
        } else if ((w & 0xFFC00000) == 0x91000000 && ((w >> 10) & 0xFFF) == 0x10 && ((w >> 5) & 31) == (w & 31)) {
            plus16[w & 31] = loaded[w & 31] != 0;  // add xA, xA, #0x10
        } else if ((w & 0xFFC003E0) == 0xF9000000 || (w & 0xFFC00000) == 0xF9000000) {  // str xt, [xn, #imm]
            const int rt = w & 31;
            if (((w >> 10) & 0xFFF) == 0 && plus16[rt]) out.push_back(loaded[rt]);
        }
    }
    return out;
}

// The dialog's own vtable: the last vtable its create function stores, or else the last one stored by the first
// function it calls that stores one (its constructor).
uint64_t FindVtable(const Image& im, uint64_t create, bool own_draw) {
    uint64_t found = 0;
    for (uint64_t v : VtableStores(im, create, 200))
        if (LooksLikeVtable(im, v, own_draw)) found = v;
    if (found) return found;
    int calls = 0;
    for (uint64_t pc = create; pc < create + 4 * 200 && calls < 12 && im.InText(pc); pc += 4) {
        const uint32_t w = im.Insn(pc);
        if (w == kRet) break;
        if ((w & 0xFC000000) != 0x94000000) continue;  // bl
        int64_t imm = int64_t(w & 0x03FFFFFF);
        if (imm & (1 << 25)) imm -= (1 << 26);
        const uint64_t target = pc + uint64_t(imm * 4);
        calls++;
        if (!im.InText(target)) continue;
        for (uint64_t v : VtableStores(im, target, 64))
            if (LooksLikeVtable(im, v, own_draw)) found = v;
        if (found) return found;
    }
    return 0;
}

// TitleStep and TitleStep_forNS wait for the first button before opening the menu.
// Match the three consecutive step handlers by their calls to set_dialog_request.
// Only observe the middle one (TitlePressStartWait), never the preceding movie.
std::vector<uint64_t> PressStartSlots(const Image& im) {
    auto request = [&](uint64_t pc, unsigned id, unsigned state) -> uint64_t {
        if (!im.InText(pc) || !im.InText(pc + 8) ||
            im.Insn(pc) != (0x52800000u | (id << 5)) ||  // mov w0, #id
            im.Insn(pc + 4) != (state ? 0x320003e1u : 0x2a1f03e1u)) return 0;
        const uint32_t bl = im.Insn(pc + 8);
        if ((bl >> 26) != 0x25) return 0;
        const int64_t offset = int64_t((bl & 0x03ffffff) ^ 0x02000000) - 0x02000000;
        return pc + 8 + offset * 4;
    };
    std::vector<uint64_t> slots;
    for (uint64_t slot = im.data_lo + 8; im.InData(slot + 8); slot += 8) {
        const uint64_t wait = im.Ptr(slot);
        if (!im.InText(wait)) continue;
        const uint64_t set = request(wait + 0x40, 41, 0);
        if (!im.InText(set) || request(wait + 0x4c, 217, 0) != set) continue;
        const uint64_t movie = im.Ptr(slot - 8), next = im.Ptr(slot + 8);
        if (im.InText(movie) && im.InText(next) && request(movie + 0x44, 38, 1) == set &&
            request(next + 0x10, 139, 1) == set) slots.push_back(slot);
    }
    return slots;
}

// Executable page for the update stubs and our `ret`.
uint32_t* g_code = nullptr;
size_t g_code_used = 0;  // in 32-bit words
constexpr size_t kCodeWords = 1024;

bool MakeCodePage() {
    if (g_code) return true;
    void* p = mmap(nullptr, kCodeWords * 4, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) return false;
    g_code = static_cast<uint32_t*>(p);
    g_code[0] = kRet;
    g_code_used = 4;  // keep the stubs 16-byte aligned
    return true;
}

bool SealCodePage() {
    __builtin___clear_cache(reinterpret_cast<char*>(g_code), reinterpret_cast<char*>(g_code + kCodeWords));
    return mprotect(g_code, kCodeWords * 4, PROT_READ | PROT_EXEC) == 0;
}

// Stub: probe->self = x0; probe->count++; jump to `original`. 48 bytes.
uint64_t MakeProbeStub(Probe* probe, uint64_t original) {
    uint32_t* s = g_code + g_code_used;
    s[0] = 0x58000110;  // ldr x16, #32        (probe)
    s[1] = 0xF9000200;  // str x0, [x16]
    s[2] = 0xF9400611;  // ldr x17, [x16, #8]
    s[3] = 0x91000631;  // add x17, x17, #1
    s[4] = 0xF9000611;  // str x17, [x16, #8]
    s[5] = 0x580000B0;  // ldr x16, #20        (original)
    s[6] = 0xD61F0200;  // br x16
    s[7] = 0xD503201F;  // nop
    const uint64_t lit[2] = {reinterpret_cast<uint64_t>(probe), original};
    memcpy(s + 8, lit, sizeof lit);
    g_code_used += 12;
    return reinterpret_cast<uint64_t>(s);
}

// ---- hiding pieces of the live HUD ------------------------------------------------------------------------------

// The level from which a child of the HUD dialog is hidden, by its name; 0 = never.
int LevelFor(const std::string& n0) {
    std::string n = n0;
    if (n.rfind("Ins_", 0) == 0) n = n.substr(4);
    while (!n.empty() && n[0] == ' ') n.erase(0, 1);
    static const char* const kGauge[] = {"plate_hp1", "plate_hp", "bar_0_hp", "bar_1_hp", "bar_2_hp", "plate_sp",
                                         "bar_0_sp", "bar_1_sp", "bar_2_sp", "HP icon", "SP icon", "HP_endbar",
                                         "SP_endbar", "HP_startbar", "SP_startbar", "bar_BG_0", "bar_BG_1",
                                         "bar_start", "bar_start1", "F20-02", "soul_param"};
    for (const char* g : kGauge)
        if (n == g) return kCompanion;
    static const char* const kRest[] = {"F20-00_", "text_magic_name", "text_item_name", "F20_state_abnormal",
                                        "icon_state", "icon_broke_"};
    for (const char* g : kRest)
        if (n.rfind(g, 0) == 0) return kAll;
    return 0;
}

bool InHeap(uint64_t p) { return p && hle::os::GuestHeapContains(reinterpret_cast<void*>(p)); }

uint64_t g_image_lo = 0, g_image_hi = 0;  // the game image (its strings can live there too)
bool Readable(uint64_t p) { return InHeap(p) || (p >= g_image_lo && p + 8 <= g_image_hi); }

// The UTF-16 name as ASCII ('?' for anything else).
std::string ChildName(uint64_t child) {
    const uint64_t np = *reinterpret_cast<const uint64_t*>(child + 0x30);
    if (!Readable(np)) return {};
    const uint64_t sp = *reinterpret_cast<const uint64_t*>(np);
    if (!Readable(sp)) return {};
    const char16_t* s = reinterpret_cast<const char16_t*>(sp);
    std::string out;
    for (int i = 0; i < 64 && s[i]; i++) out.push_back(s[i] < 128 ? char(s[i]) : '?');
    return out;
}

std::map<uint64_t, uint64_t> g_clone_of;  // original vtable address point -> copy with an empty draw slot
std::map<uint64_t, uint64_t> g_orig_of;   // copy -> original

uint64_t CloneOf(uint64_t vptr) {
    auto it = g_clone_of.find(vptr);
    if (it != g_clone_of.end()) return it->second;
    constexpr size_t kSlots = 72;  // more than any dialog or object vtable uses
    auto* copy = new uint64_t[2 + kSlots];
    memcpy(copy, reinterpret_cast<const void*>(vptr - 0x10), sizeof(uint64_t) * (2 + kSlots));
    copy[2 + kDrawSlot] = g_ret;
    const uint64_t point = reinterpret_cast<uint64_t>(copy + 2);
    g_clone_of[vptr] = point;
    g_orig_of[point] = vptr;
    return point;
}

uint64_t g_hud = 0;          // the HUD dialog the level was applied to
int g_applied = kShown;
uint64_t g_seen_count = 0;   // its update count when last looked at

void Apply(uint64_t hud, int level) {
    const int32_t count = *reinterpret_cast<const int32_t*>(hud + 0x20);
    const uint64_t arr = *reinterpret_cast<const uint64_t*>(hud + 0x18);
    if (count <= 0 || count > 1024 || !InHeap(arr)) {
        LOGW(kTag, "game HUD: its pieces were not found (%d)", int(count));
        return;
    }
    int hidden = 0, known = 0;
    for (int i = 0; i < count; i++) {
        const uint64_t c = reinterpret_cast<const uint64_t*>(arr)[i];
        if (!InHeap(c)) continue;
        const int from = LevelFor(ChildName(c));
        if (!from) continue;
        known++;
        uint64_t* vp = reinterpret_cast<uint64_t*>(c);
        const uint64_t cur = __atomic_load_n(vp, __ATOMIC_ACQUIRE);
        const auto orig_it = g_orig_of.find(cur);
        const uint64_t orig = orig_it != g_orig_of.end() ? orig_it->second : cur;
        const uint64_t want = level >= from ? CloneOf(orig) : orig;
        if (want != cur) __atomic_store_n(vp, want, __ATOMIC_RELEASE);
        if (level >= from) hidden++;
    }
    LOGI(kTag, "game HUD: %s (%d of %d known pieces hidden, %d children)",
         level >= kAll ? "hidden" : level >= kCompanion ? "gauges, humanity and souls hidden" : "shown", hidden,
         known, int(count));
}

// ---- phases -----------------------------------------------------------------------------------------------------
std::mutex g_phase_mutex;
uint64_t g_last_count[kProbes];
std::chrono::steady_clock::time_point g_last_change[kProbes];
int g_phase = kOther;
bool g_ready = false;
}  // namespace

void Init(uintptr_t base, const loader::NsoImage& nso) {
    Image im{base,
             base + nso.text.mem_offset, base + nso.text.mem_offset + nso.text.size,
             base + nso.rodata.mem_offset, base + nso.rodata.mem_offset + nso.rodata.size,
             base + nso.data.mem_offset, base + nso.data.mem_offset + nso.data.size};
    g_image_lo = base;
    g_image_hi = base + nso.image_size();
    // 1. The class names in .rodata.
    std::map<uint64_t, int> by_string;
    for (int k = 0; k < kDialogs; k++) {
        std::string needle(1, '\0');
        needle += kProbeClass[k];
        needle.push_back('\0');
        const void* hit = memmem(reinterpret_cast<const void*>(im.ro_lo), size_t(im.ro_hi - im.ro_lo), needle.data(),
                                 needle.size());
        if (hit) by_string[uint64_t(reinterpret_cast<uintptr_t>(hit)) + 1] = k;
        else LOGW(kTag, "%s not found", kProbeClass[k]);
    }
    // 2. One pass over .text for "adrp / add" pairs addressing one of them: the type registrations.
    std::map<int, uint64_t> reg;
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
    // 3. Type object -> create -> vtable (PCGauge first: its draw slot is the reference); then the update stubs.
    std::vector<uint64_t> vts(kDialogs, 0);
    for (int k = 0; k < kDialogs; k++) {
        auto it = reg.find(k);
        if (it != reg.end())
            for (uint64_t type_vt : GotLoads(im, it->second - 4 * 16, it->second)) {
                const uint64_t create = im.Ptr(type_vt + 0x10 + 8 * kCreateSlot);
                if (!im.InData(type_vt) || !im.InText(create)) continue;
                vts[k] = FindVtable(im, create, k == kProbeTitle);  // the title draws itself
                if (vts[k]) break;
            }
        if (!vts[k]) {
            LOGW(kTag, "%s's vtable not found", kProbeClass[k]);
            continue;
        }
        if (!g_draw) g_draw = im.Ptr(Slot(vts[k], kDrawSlot));
    }
    if (!vts[kProbeGauge]) return;  // nothing to do without the HUD
    if (!MakeCodePage()) {
        LOGW(kTag, "no code page for the HUD probes");
        return;
    }
    g_ret = reinterpret_cast<uint64_t>(g_code);
    uint64_t stubs[kDialogs] = {};
    for (int k = 0; k < kDialogs; k++) {
        if (!vts[k]) continue;
        const uint64_t update = im.Ptr(Slot(vts[k], kUpdateSlot));
        if (im.InText(update)) stubs[k] = MakeProbeStub(&g_probe[k], update);
    }
    const auto prompts = PressStartSlots(im);
    std::vector<uint64_t> prompt_stubs;
    if (prompts.size() <= 2) {
        for (auto slot : prompts)
            prompt_stubs.push_back(MakeProbeStub(&g_probe[kProbePressStart], im.Ptr(slot)));
    }
    if (!SealCodePage()) {  // the vtables are not touched yet: nothing to undo
        LOGW(kTag, "could not make the HUD probes executable");
        return;
    }
    int found = 0;
    for (int k = 0; k < kDialogs; k++) {
        if (!stubs[k]) continue;
        __atomic_store_n(reinterpret_cast<uint64_t*>(Slot(vts[k], kUpdateSlot)), stubs[k], __ATOMIC_RELEASE);
        found++;
        LOGI(kTag, "%s: vtable main+0x%llx, update probed", kProbeClass[k], (unsigned long long)(vts[k] - base));
    }
    for (size_t i = 0; i < prompt_stubs.size(); ++i)
        __atomic_store_n(reinterpret_cast<uint64_t*>(prompts[i]), prompt_stubs[i], __ATOMIC_RELEASE);
    LOGI(kTag, "Title prompt handlers probed: %zu", prompt_stubs.size());
    g_ready = stubs[kProbeGauge] != 0;
    LOGI(kTag, "HUD and screen probes ready (%d of %d)", found, int(kDialogs));
}

void SetLevel(int level) { g_level.store(level, std::memory_order_relaxed); }

void Tick() {
    if (!g_ready) return;
    const uint64_t hud = g_probe[kProbeGauge].self, count = g_probe[kProbeGauge].count;
    if (!InHeap(hud)) return;
    const int level = g_level.load(std::memory_order_relaxed);
    if (hud != g_hud) {  // a new HUD (a game loaded): the old one and its children are gone
        g_hud = hud;
        g_applied = kShown;
        g_seen_count = count;
        return;
    }
    // Applied while the HUD updates (it exists and is set up), on each change of level.
    if (level != g_applied && count != g_seen_count) {
        Apply(hud, level);
        g_applied = level;
    }
    g_seen_count = count;
}

int CurrentPhase() {
    std::lock_guard<std::mutex> lk(g_phase_mutex);
    if (!g_ready) return kPlaying;  // without probes: the page decides from the player data alone
    const auto now = std::chrono::steady_clock::now();
    bool active[kProbes];
    for (int k = 0; k < kProbes; k++) {
        const uint64_t c = g_probe[k].count;
        if (c != g_last_count[k]) {
            g_last_count[k] = c;
            g_last_change[k] = now;
        }
        active[k] = c != 0 && now - g_last_change[k] < std::chrono::milliseconds(400);
    }
    const bool title = active[kProbeTitle] || active[kProbePressStart];
    const int before = g_phase;
    if (active[kProbeLoading]) g_phase = kLoading;
    else if (title) g_phase = kOther;
    else if (active[kProbeGauge]) g_phase = kPlaying;
    // Otherwise unchanged: menus or a pause can stop an update for a while.
    if (g_phase != before)
        LOGI(kTag, "screen: %s", g_phase == kLoading ? "loading" : g_phase == kPlaying ? "playing" : "title / other");
    // Keep the latched display phase unchanged. Only allow title interactions while the
    // title menu or first-button prompt is live and neither a loading screen nor gameplay has been observed recently.
    if (g_phase == kOther && title && !active[kProbeGauge]) return kTitle;
    return g_phase;
}

}  // namespace hud
}  // namespace dsr
