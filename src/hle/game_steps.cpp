// The game's map-loading state machine, logged during stalled loading screens (issue #134).
//
// The engine loads a map through a "MoveMapStep" object: a small state machine whose current step (an int at +0xc;
// the step functions are a table at +0x20) runs once a frame from the main thread. Version 1.0.3 of the game keeps
// the step names (STEP_BeginInit, STEP_MsbLoad, STEP_MsbLoadWait, STEP_WorldResWait, ... STEP_MoveMap, STEP_Finish)
// in a table right after the class's vtable; 1.0.0 has the same class without the names. A stalled loading screen
// sits in one of the Wait / Check steps: which one says what the game waits for.
//
// Nothing here depends on a game build's addresses: the class is found in the loaded game by its name. The function
// returning the name (adrp x0 / add x0 / ret) is the vtable's slot 5 (vtable + 0x28); its step-name getter and step
// update follow, then (1.0.3) the name table at vtable + 0x40. Objects are found by scanning the guest heap for
// that vtable pointer. Memory is read through /proc/self/mem (a page that cannot be read is skipped, not a crash).
#include <fcntl.h>
#include <unistd.h>

#include <cstdint>
#include <cstdio>
#include <algorithm>
#include <cstring>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <string>
#include <vector>

#include <chrono>

#include "arch/arch.h"
#include "common/log.h"
#include "hle/os/heap.h"
#include "runtime/runtime.h"

namespace dsr::hle::game {
namespace {
constexpr const char* kTag = "game";

int MemFd() {
    static int fd = open("/proc/self/mem", O_RDONLY | O_CLOEXEC);
    return fd;
}
bool Read(uintptr_t a, void* out, size_t n) {
    const int fd = MemFd();
    return fd >= 0 && pread64(fd, out, n, off64_t(a)) == ssize_t(n);
}
template <typename F>
void ForChunks(uintptr_t begin, size_t size, size_t overlap, F&& f) {
    constexpr size_t kChunk = 4u << 20;
    std::vector<uint8_t> buf(kChunk + overlap);
    for (size_t off = 0; off < size; off += kChunk) {
        const size_t n = std::min(kChunk + overlap, size - off);
        if (Read(begin + off, buf.data(), n)) {
            if (!f(begin + off, buf.data(), n)) return;
            continue;
        }
        // Part of it unreadable: 64 KB at a time, the unreadable pieces skipped.
        constexpr size_t kPiece = 64u << 10;
        for (size_t p = 0; p < n; p += kPiece) {
            const size_t m = std::min(kPiece + overlap, n - p);
            if (Read(begin + off + p, buf.data(), m) && !f(begin + off + p, buf.data(), m)) return;
        }
    }
}
std::string CString(uintptr_t a) {
    char s[64] = {};
    if (!Read(a, s, sizeof s - 1)) return "";
    return std::string(s, strnlen(s, sizeof s - 1));
}

struct StepClass {
    const char* name;
    bool searched = false;
    uintptr_t vtable = 0;
    std::vector<std::string> steps;  // names, when the game has them
    std::vector<uintptr_t> last;     // objects found by the last scan (checked first: the scan reads the whole heap)
};

std::string Hex(uintptr_t a, size_t n) {
    std::vector<uint64_t> w((n + 7) / 8);
    if (!Read(a, w.data(), w.size() * 8)) return "(unreadable)";
    std::string s;
    char b[20];
    for (uint64_t v : w) {
        snprintf(b, sizeof b, "%s%016llx", s.empty() ? "" : " ", (unsigned long long)v);
        s += b;
    }
    return s;
}

// STEP_AreaResCheck / STEP_BlockResCheck (1.0.3): the step calls two checks on the object at +0x60 (call it A) and
// moves on once both pass. One of them (main+0x34ec64) walks a list in A->+0x8 (M): count at M+0xd70, entries of
// 0xd8 bytes at M+0xd78, and passes when every entry's state (+0x2c) is 0 or 6. The other (main+0x3426e8) reads
// A+0x10 and A+0x70. Logged raw: which entry is stuck, in which state, says what the area waits for.
void LogAreaRes(uintptr_t obj) {
    uint64_t a = 0, m = 0;
    if (!Read(obj + 0x60, &a, 8) || !a) return;
    LOGW(kTag, "  area resources A=0x%llx: %s", (unsigned long long)a, Hex(a, 0x80).c_str());
    if (!Read(a + 0x8, &m, 8) || !m) return;
    int32_t n = 0, n2 = 0;
    uint64_t arr = 0, arr2 = 0;
    Read(m + 0xd70, &n, 4);
    Read(m + 0xd78, &arr, 8);
    Read(m + 0xd88, &n2, 4);
    Read(m + 0xd90, &arr2, 8);
    LOGW(kTag, "  M=0x%llx: %d entries at 0x%llx, %d blocks at 0x%llx | M+0xd70..0xdb0: %s", (unsigned long long)m, n,
         (unsigned long long)arr, n2, (unsigned long long)arr2, Hex(m + 0xd70, 0x40).c_str());
    for (int i = 0; arr && i < n && i < 24; i++) {
        const uintptr_t e = arr + uintptr_t(i) * 0xd8;
        int32_t st = -1;
        Read(e + 0x2c, &st, 4);
        LOGW(kTag, "    entry %d state %d%s: %s", i, st, st == 0 || st == 6 ? "" : "  <- not done",
             Hex(e, 0x60).c_str());
    }
    for (int i = 0; arr2 && i < n2 && i < 24; i++) {
        const uintptr_t e = arr2 + uintptr_t(i) * 0x268;
        int32_t st = -1;
        Read(e + 0x78, &st, 4);
        LOGW(kTag, "    block %d state %d: %s", i, st, Hex(e + 0x20, 0x60).c_str());
    }
}
StepClass g_classes[] = {{"MoveMapStep"}, {"NetworkCheckStep"}};

void Locate(StepClass& c) {
    c.searched = true;
    const loader::Module& m = dsr::GetRuntime().main;
    const uintptr_t base = m.base();
    const size_t size = m.size();
    // The class name, as a whole string.
    const std::string want = std::string(1, '\0') + c.name + std::string(1, '\0');
    uintptr_t str = 0;
    ForChunks(base, size, 64, [&](uintptr_t at, const uint8_t* p, size_t n) {
        const void* hit = memmem(p, n, want.data(), want.size());
        if (hit) str = at + (static_cast<const uint8_t*>(hit) - p) + 1;
        return !hit;
    });
    if (!str) return;
    // The function returning it: adrp x0, page; add x0, x0, #lo; ret.
    uintptr_t fn = 0;
    ForChunks(base, size, 12, [&](uintptr_t at, const uint8_t* p, size_t n) {
        for (size_t i = 0; i + 12 <= n; i += 4) {
            uint32_t w[3];
            memcpy(w, p + i, 12);
            if ((w[0] & 0x9f00001f) != 0x90000000 || w[2] != 0xd65f03c0 || (w[1] & 0xffc003ff) != 0x91000000) continue;
            const uintptr_t pc = at + i;
            int64_t imm = int64_t((((w[0] >> 5) & 0x7ffff) << 2) | ((w[0] >> 29) & 3));
            if (imm & (1 << 20)) imm -= 1 << 21;
            const uintptr_t t = (pc & ~uintptr_t(0xfff)) + uintptr_t(imm << 12) + ((w[1] >> 10) & 0xfff);
            if (t == str) {
                fn = pc;
                return false;
            }
        }
        return true;
    });
    if (!fn) return;
    // The vtable slot holding it (slot 5), checked: the next two slots point into the game too.
    ForChunks(base, size, 8, [&](uintptr_t at, const uint8_t* p, size_t n) {
        for (size_t i = 0; i + 8 <= n; i += 8) {
            uint64_t v;
            memcpy(&v, p + i, 8);
            if (v != fn) continue;
            uint64_t next[2];
            if (!Read(at + i + 8, next, sizeof next) || !m.Contains(next[0]) || !m.Contains(next[1])) continue;
            c.vtable = at + i - 0x28;
            return false;
        }
        return true;
    });
    if (!c.vtable) return;
    // Step names (1.0.3): a table of string pointers right after the vtable's slots.
    for (int i = 0; i < 32; i++) {
        uint64_t p = 0;
        if (!Read(c.vtable + 0x40 + 8 * i, &p, 8) || !m.Contains(p)) break;
        const std::string s = CString(p);
        if (s.rfind("STEP_", 0) != 0) break;
        c.steps.push_back(s);
    }
    LOGI(kTag, "%s: vtable main+0x%lx, %zu step names", c.name, (unsigned long)(c.vtable - base), c.steps.size());
}
}  // namespace

void LogLoadingSteps() {
    static std::mutex mu;
    std::lock_guard<std::mutex> lk(mu);
    uintptr_t heap = 0;
    size_t heap_size = 0;
    os::GuestHeapRange(&heap, &heap_size);
    if (!heap) return;
    const uintptr_t base = dsr::GetRuntime().main.base();
    for (StepClass& c : g_classes) {
        if (!c.searched) Locate(c);
        if (!c.vtable) {
            LOGW(kTag, "%s: not found in this game build", c.name);
            continue;
        }
        int found = 0;
        auto report = [&](uintptr_t obj) {
            uint64_t f[12] = {};
            if (!Read(obj, f, sizeof f) || f[0] != c.vtable) return false;
            const int step = int32_t(f[1] >> 32);  // +0xc
            const char* name = step >= 0 && size_t(step) < c.steps.size() ? c.steps[size_t(step)].c_str()
                               : c.steps.empty()                            ? "(this build has no step names)"
                                                                            : "(out of range)";
            LOGW(kTag, "%s @0x%lx: step %d %s | +0x00..0x58: %016llx %016llx %016llx %016llx %016llx %016llx "
                       "%016llx %016llx %016llx %016llx %016llx %016llx",
                 c.name, (unsigned long)obj, step, name, (unsigned long long)(f[0] - base),
                 (unsigned long long)f[1], (unsigned long long)f[2], (unsigned long long)f[3],
                 (unsigned long long)f[4], (unsigned long long)f[5], (unsigned long long)f[6],
                 (unsigned long long)f[7], (unsigned long long)f[8], (unsigned long long)f[9],
                 (unsigned long long)f[10], (unsigned long long)f[11]);
            if (strstr(name, "ResCheck")) LogAreaRes(obj);
            found++;
            return true;
        };
        // The objects found last time, if they are still there; otherwise a scan of the heap (seconds of reads).
        std::vector<uintptr_t> now;
        for (uintptr_t obj : c.last)
            if (report(obj)) now.push_back(obj);
        if (now.empty())
            ForChunks(heap, heap_size, 0, [&](uintptr_t at, const uint8_t* p, size_t n) {
                for (size_t i = 0; i + 8 <= n; i += 8) {
                    uint64_t v;
                    memcpy(&v, p + i, 8);
                    if (v == c.vtable && report(at + i)) now.push_back(at + i);
                    if (now.size() >= 6) return false;
                }
                return true;
            });
        c.last = now;
        if (!found) LOGW(kTag, "%s: no object in the guest heap (not loading a map through it)", c.name);
    }
}

// ---- STEP_AreaResCheck probe (issues #134, #85; game builds df3766a2 and 6569410c, both 1.0.3) ----
// The step (main+0x6b86fc) passes once two checks on the area object A (MoveMapStep +0x60) do:
//   main+0x3426e8 (A, dt, two global floats): true when four resource managers all report their sets ready -
//     M1 main+0x399c1c (M1, A+0x78): per item main+0x38ff08, with progress counters at M1+0x1160..0x1168
//     M2 main+0x3aa0ec (M2): per item main+0x3a6dc8, counters at M2+0xed8..0xee0
//     M3 main+0x3d2cd8 (M3): per item main+0x3cce00
//     M4 main+0x3180e8 (M4)
//   main+0x34ec64 (A+0x8): every area entry idle or done (the #134 log shows this one passing)
// The step is replaced by the same code in C++ (same calls, same order, on the main thread); while it has been
// failing for 10 s it logs, every 20 s, which manager says no and which of its items are not ready.
namespace {
uintptr_t g_b = 0;  // main's base
// Addresses (df3766a2's in the comments): the two 1.0.3 builds share the code below except the step function;
// their data (GOT slots, the repository's queues) sits at other places. The other build's values were found by
// matching the same instructions in its code.
uint64_t kStep = 0x6b86fc;
constexpr uint64_t kAreaReady = 0x3426e8, kAreaUpdate = 0x33f7b8, kEntriesDone = 0x33f734;
uint64_t kM1Got = 0x2275a00, kM2Got = 0x22759f8, kM3Got = 0x2272f78, kM4Got = 0x2272638, kQueues = 0x22bf4d0;
constexpr uint64_t kM1Check = 0x399c1c, kM2Check = 0x3aa0ec, kM3Check = 0x3d2cd8, kM4Check = 0x3180e8;
constexpr uint64_t kM1Item = 0x38ff08, kM2Item = 0x3a6dc8, kM3Item = 0x3cce00, kEntriesCheck = 0x34ec64;
uint64_t kF1Got = 0x227b910, kF2Got = 0x227b918;
struct BuildAddrs {
    const char* build;
    uint64_t step, m1, m2, m3, m4, queues, f1, f2;
};
constexpr BuildAddrs kBuilds[] = {
    {"df3766a2", 0x6b86fc, 0x2275a00, 0x22759f8, 0x2272f78, 0x2272638, 0x22bf4d0, 0x227b910, 0x227b918},
    {"6569410c", 0x6b872c, 0x2271a10, 0x2271a08, 0x226ef88, 0x226e648, 0x22bb4d0, 0x2277920, 0x2277928},
};
constexpr uint64_t kM1Sub = 0x3912a8, kM2Sub = 0x3a7818, kM3Sub = 0x3ceca8;

template <typename R = void, typename... A>
R Call(uint64_t off, A... a) {
    return arch::GuestCall<R>(reinterpret_cast<const void*>(g_b + off), a...);
}
uint64_t Global(uint64_t got) {  // the value of the global the GOT slot points at
    uint64_t p = 0, v = 0;
    if (!Read(g_b + got, &p, 8) || !p || !Read(p, &v, 8)) return 0;
    return v;
}
template <typename T>
T Field(uint64_t a, uint64_t off) {
    T v{};
    if (a) Read(a + off, &v, sizeof v);
    return v;
}

// Text a pointer leads to: an ASCII or UTF-16 string of 3+ characters (the game's names and paths), else "".
std::string TextAt(uint64_t p) {
    if (p < 0x10000) return "";
    uint8_t b[96] = {};
    if (!Read(p, b, sizeof b)) return "";
    std::string s;
    size_t i = 0;
    for (; i < sizeof b && b[i] >= 0x20 && b[i] < 0x7f; i++) s += char(b[i]);
    if (s.size() >= 3 && i < sizeof b && b[i] == 0) return s;
    s.clear();
    for (i = 0; i + 1 < sizeof b && b[i + 1] == 0 && b[i] >= 0x20 && b[i] < 0x7f; i += 2) s += char(b[i]);
    if (s.size() >= 3 && i + 1 < sizeof b && b[i] == 0 && b[i + 1] == 0) return s;
    return "";
}
// The strings a structure's pointers lead to (and those one pointer further), as " | +off "text"" pieces.
std::string Texts(uint64_t a, size_t n) {
    std::string out;
    int found = 0;
    for (size_t off = 0; off + 8 <= n && found < 6; off += 8) {
        const uint64_t p = Field<uint64_t>(a, off);
        std::string t = TextAt(p);
        if (t.empty())
            for (size_t k = 0; k < 0x40 && t.empty(); k += 8) t = TextAt(Field<uint64_t>(p, k));
        if (t.empty()) continue;
        char b[24];
        snprintf(b, sizeof b, " | +0x%zx \"", off);
        out += b + t + "\"";
        found++;
    }
    return out;
}

// A file request ("cap") of the game's resource repository (made by main+0x1ac41c and its siblings, queued by
// main+0x1a9310 / main+0x1ad940): status byte at +0x38 (a resource handle waits in its state 2 until it is 4;
// main+0x1a8a1c: 2 -> 3, main+0x1a8a34: 3 -> 4), flags at +0x39 (bits 2..4: which of the repository's queues).
void LogFileCap(const char* what, uint64_t cap) {
    if (!cap) {
        LOGW(kTag, "%s: none", what);
        return;
    }
    const uint64_t vt = Field<uint64_t>(cap, 0);
    LOGW(kTag, "%s 0x%llx: status %d, flags 0x%x (queue %u), vtable main+0x%llx: %s%s", what, (unsigned long long)cap,
         Field<uint8_t>(cap, 0x38), Field<uint32_t>(cap, 0x39), (Field<uint32_t>(cap, 0x39) >> 2) & 7,
         (unsigned long long)(vt - g_b), Hex(cap, 0x60).c_str(), Texts(cap, 0x60).c_str());
}
// The repository's request queues (main+0x22bf4d0 + 0x20 + 8 * i, i < 5; rings: head +0x28, tail +0x2c, size
// +0x30, slots +0x38), emptied a little each frame (the loop at main+0x1a98ac, with a time budget): what is waiting in them.
void LogFileQueues() {
    for (int i = 0; i < 5; i++) {
        const uint64_t q = Field<uint64_t>(g_b + kQueues, 0x20 + 8 * uint64_t(i));
        if (!q) continue;
        const int head = Field<int32_t>(q, 0x28), tail = Field<int32_t>(q, 0x2c), size = Field<int32_t>(q, 0x30);
        const uint64_t ring = Field<uint64_t>(q, 0x38);
        const int n = size > 0 ? ((tail - head) % size + size) % size : 0;
        LOGW(kTag, "  file request queue %d @0x%llx: %d waiting (head %d, tail %d, size %d) | %s", i,
             (unsigned long long)q, n, head, tail, size, Hex(q, 0x48).c_str());
        for (int k = 0; ring && size > 0 && k < n && k < 8; k++) {
            const uint64_t cap = Field<uint64_t>(ring, 8 * uint64_t((head + k) % size));
            LogFileCap("    queued", cap);
        }
    }
}

void ProbeAreaRes(uint64_t a, double stalled_s) {
    const uint64_t m1 = Global(kM1Got), m2 = Global(kM2Got), m3 = Global(kM3Got), m4 = Global(kM4Got);
    const uint64_t set = Field<uint64_t>(a, 0x78), entries = Field<uint64_t>(a, 0x8);
    const bool r1 = m1 && Call<bool>(kM1Check, m1, set);
    const bool r2 = m2 && Call<bool>(kM2Check, m2);
    const bool r3 = m3 && Call<bool>(kM3Check, m3);
    const bool r4 = m4 && Call<bool>(kM4Check, m4);
    const bool r5 = entries && Call<bool>(kEntriesCheck, entries);
    LOGW(kTag,
         "STEP_AreaResCheck failing for %.0f s: M1 %s (0x%llx, counters %d %d %d) | M2 %s (0x%llx, counters %d %d "
         "%d) | M3 %s (0x%llx) | M4 %s (0x%llx, +0x1e18 %llx) | area entries %s | A+0x78 0x%llx",
         stalled_s, r1 ? "ready" : "NOT READY", (unsigned long long)m1, Field<int32_t>(m1, 0x1160),
         Field<int32_t>(m1, 0x1164), Field<int32_t>(m1, 0x1168), r2 ? "ready" : "NOT READY", (unsigned long long)m2,
         Field<int32_t>(m2, 0xed8), Field<int32_t>(m2, 0xedc), Field<int32_t>(m2, 0xee0), r3 ? "ready" : "NOT READY",
         (unsigned long long)m3, r4 ? "ready" : "NOT READY", (unsigned long long)m4,
         (unsigned long long)Field<uint64_t>(m4, 0x1e18), r5 ? "done" : "NOT DONE", (unsigned long long)set);
    // An item's parts (count at +0x10, array at +0x18; M1 0x98 bytes each, checked by main+0x3912a8; M2 0x80, by
    // main+0x3a7818; M3 0x168, by main+0x3ceca8): the ones not ready, with what they name. M1's parts list their
    // resources (count +0x48, array +0x50, 0xc8 bytes each): ready when the state bytes at +0x70 and (unless bit 3
    // of +0xb0) +0x98 are 6 (main+0x391b48).
    auto Subs = [&](const char* name, uint64_t it) {
        const int n = Field<int32_t>(it, 0x10);
        const uint64_t arr = Field<uint64_t>(it, 0x18);
        const char mgr = name[1];
        const uint64_t stride = mgr == '1' ? 0x98 : mgr == '2' ? 0x80 : 0x168;
        for (int k = 0; arr && k < n && k < 12; k++) {
            const uint64_t sub = arr + uint64_t(k) * stride;
            int32_t c[3] = {};
            const bool ok = mgr == '1'   ? Call<bool>(kM1Sub, sub, set, Field<int32_t>(m1, 0x10), &c[0], &c[1], &c[2])
                            : mgr == '2' ? Call<bool>(kM2Sub, sub, &c[0], &c[1], &c[2])
                                         : Call<bool>(kM3Sub, sub);
            LOGW(kTag, "    %s part %d of %d %s (counters %d %d %d): %s%s", name, k, n, ok ? "ready" : "NOT READY", c[0],
                 c[1], c[2], Hex(sub, 0x60).c_str(), Texts(sub, stride).c_str());
            if (ok || mgr != '1') continue;
            const int nr = Field<int32_t>(sub, 0x48);
            const uint64_t res = Field<uint64_t>(sub, 0x50);
            // What the part check asks of each resource is left in its target byte (+0xb2, set by main+0x38da14
            // during the check): 0 = not wanted here, 2 = the first half (state at +0x70), 4 = both halves (+0x98
            // too). The current step is +0xb1. A wanted resource whose halves are not at state 6 holds the load.
            int shown = 0, waiting = 0, wanted = 0;
            for (int r = 0; res && r < nr; r++) {
                const uint64_t e = res + uint64_t(r) * 0xc8;
                const int s1 = Field<int8_t>(e, 0x70), s2 = Field<int8_t>(e, 0x98);
                const int target = Field<uint8_t>(e, 0xb2), step = Field<int8_t>(e, 0xb1);
                if (target == 0) continue;
                wanted++;
                if (s1 == 6 && (target != 4 || s2 == 6)) continue;
                waiting++;
                if (shown++ >= 8) continue;
                LOGW(kTag,
                     "      resource %d of %d WANTED (target %d, step %d): first half state %d (next %d, flags 0x%x), "
                     "second half state %d (next %d, flags 0x%x) | +0xb0 0x%x%s",
                     r, nr, target, step, s1, Field<int8_t>(e, 0x71), Field<uint8_t>(e, 0x72), s2,
                     Field<int8_t>(e, 0x99), Field<uint8_t>(e, 0x9a), Field<uint8_t>(e, 0xb0), Texts(e, 0xc8).c_str());
                LogFileCap("        first half's file request", Field<uint64_t>(e, 0x60 + 0x18));
                if (target == 4) LogFileCap("        second half's file request", Field<uint64_t>(e, 0x88 + 0x18));
            }
            LOGW(kTag, "      %d of %d resources wanted, %d of them not ready", wanted, nr, waiting);
        }
    };
    auto items = [&](const char* name, uint64_t m, uint64_t count_off, uint64_t items_off, auto check) {
        const int n = Field<int32_t>(m, count_off);
        const uint64_t base = Field<uint64_t>(m, items_off);
        int shown = 0;
        for (int i = 0; base && i < n && shown < 16; i++) {
            const uint64_t it = base + uint64_t(i) * 0x20;
            int32_t c[3] = {};
            if (check(it, c)) continue;
            shown++;
            const uint64_t obj = Field<uint64_t>(it, 0);
            LOGW(kTag, "  %s item %d of %d not ready (counters %d %d %d): %s | *item: %s%s", name, i, n, c[0], c[1],
                 c[2], Hex(it, 0x20).c_str(), obj ? Hex(obj, 0x60).c_str() : "-", Texts(it, 0x20).c_str());
            Subs(name, it);
        }
    };
    if (!r1)
        items("M1", m1, 0x14, 0x18, [&](uint64_t it, int32_t* c) {
            return Call<bool>(kM1Item, it, set, Field<int32_t>(m1, 0x10), &c[0], &c[1], &c[2]);
        });
    if (!r2) items("M2", m2, 0x10, 0x18, [&](uint64_t it, int32_t* c) { return Call<bool>(kM2Item, it, &c[0], &c[1], &c[2]); });
    if (!r3) items("M3", m3, 0x10, 0x18, [&](uint64_t it, int32_t*) { return Call<bool>(kM3Item, it); });
    if (!r4) LOGW(kTag, "  M4: %s | +0x170: %s", Hex(m4, 0x40).c_str(), Hex(m4 + 0x170, 0x60).c_str());
    if (!(r1 && r2 && r3 && r4)) LogFileQueues();
    if (entries) {  // the areas being loaded (the items above point at them): their names
        const int n = Field<int32_t>(entries, 0xd70);
        const uint64_t arr = Field<uint64_t>(entries, 0xd78);
        for (int i = 0; arr && i < n && i < 9; i++) {
            const uint64_t e = arr + uint64_t(i) * 0xd8;
            if (Field<int32_t>(e, 0x2c) == 0) continue;
            const uint64_t area = Field<uint64_t>(e, 0x8);
            LOGW(kTag, "  area entry %d (state %d) -> 0x%llx: %s%s%s", i, Field<int32_t>(e, 0x2c),
                 (unsigned long long)area, Hex(area, 0x40).c_str(), Texts(area, 0x40).c_str(), Texts(e, 0xd8).c_str());
        }
    }
}

// ---- Map streaming watch (issue #85: level pieces missing in play) ----
// Every 10 s, from a thread of its own and by reading memory only (nothing of the game's is called), the map
// pieces two of the managers above want loaded are checked:
//   M1 (collision): items (count +0x14, array +0x18, 0x20 each) -> parts (count +0x10, array +0x18, 0x98 each) ->
//     resources (count +0x48, array +0x50, 0xc8 each): wanted when the target byte +0xb2 is not 0; loaded when the
//     first half's state (+0x70) is 6 and, for target 4, the second's (+0x98) too.
//   M2: items (count +0x10, array +0x18) -> parts (array +0x18, 0x80 each) -> resources (count +0x38, array +0x40,
//     0x80 each; main+0x3a7818): wanted when +0x61 is 2 (main+0x3a4c18), loaded when +0x28 is 6.
// A piece wanted and not loaded for 15 s is logged once (what it is, its state, its file request), and again when
// it loads. Nothing is logged while everything wanted is loaded. The structures can change under the reads (a map
// unloading): reads of freed memory give nonsense, which the sanity limits keep from going far.
struct Stuck {
    std::chrono::steady_clock::time_point since;
    bool reported = false;
    std::string what;
};
std::vector<uint8_t> ReadBlock(uint64_t a, size_t n) {
    std::vector<uint8_t> v(n);
    if (!a || !n || n > (8u << 20) || !Read(a, v.data(), n)) v.clear();
    return v;
}
template <typename T>
T At(const std::vector<uint8_t>& v, size_t off) {
    T x{};
    if (off + sizeof x <= v.size()) memcpy(&x, v.data() + off, sizeof x);
    return x;
}
void StreamWatch() {
    using Clock = std::chrono::steady_clock;
    std::unordered_map<uint64_t, Stuck> stuck;
    for (;;) {
        std::this_thread::sleep_for(std::chrono::seconds(10));
        const Clock::time_point now = Clock::now();
        std::unordered_map<uint64_t, Stuck> seen;
        int wanted = 0, missing = 0;
        auto visit = [&](const char* mgr_name, uint64_t m, uint64_t count_off, uint64_t part_stride, uint64_t rc_off,
                         uint64_t ra_off, uint64_t rstride, auto is_wanted, auto is_loaded) {
            const int ni = Field<int32_t>(m, count_off);
            const uint64_t items = Field<uint64_t>(m, 0x18);
            if (!m || ni <= 0 || ni > 64 || !items) return;
            const std::vector<uint8_t> iv = ReadBlock(items, size_t(ni) * 0x20);
            for (int i = 0; i < ni && !iv.empty(); i++) {
                const int np = At<int32_t>(iv, size_t(i) * 0x20 + 0x10);
                const uint64_t parts = At<uint64_t>(iv, size_t(i) * 0x20 + 0x18);
                if (np <= 0 || np > 64 || !parts) continue;
                const std::vector<uint8_t> pv = ReadBlock(parts, size_t(np) * part_stride);
                for (int k = 0; k < np && !pv.empty(); k++) {
                    const int nr = At<int32_t>(pv, size_t(k) * part_stride + rc_off);
                    const uint64_t res = At<uint64_t>(pv, size_t(k) * part_stride + ra_off);
                    if (nr <= 0 || nr > 8192 || !res) continue;
                    const std::vector<uint8_t> rv = ReadBlock(res, size_t(nr) * rstride);
                    for (int r = 0; r < nr && !rv.empty(); r++) {
                        const uint8_t* e = rv.data() + size_t(r) * rstride;
                        if (!is_wanted(e)) continue;
                        wanted++;
                        if (is_loaded(e)) continue;
                        missing++;
                        const uint64_t addr = res + uint64_t(r) * rstride;
                        auto it = stuck.find(addr);
                        Stuck st = it != stuck.end() ? it->second : Stuck{now, false, ""};
                        if (!st.reported && now - st.since >= std::chrono::seconds(15)) {
                            st.reported = true;
                            char head[96];
                            snprintf(head, sizeof head, "%s item %d part %d resource %d of %d", mgr_name, i, k, r, nr);
                            st.what = head + Texts(addr, rstride);
                            LOGW(kTag, "map streaming: %s wanted and not loaded for %.0f s: %s", st.what.c_str(),
                                 std::chrono::duration<double>(now - st.since).count(), Hex(addr, rstride).c_str());
                            if (mgr_name[1] == '1') {
                                LogFileCap("  first half's file request", Field<uint64_t>(addr, 0x60 + 0x18));
                                if (e[0xb2] == 4) LogFileCap("  second half's file request", Field<uint64_t>(addr, 0x88 + 0x18));
                            }
                        }
                        seen[addr] = st;
                    }
                }
            }
        };
        visit("M1", Global(kM1Got), 0x14, 0x98, 0x48, 0x50, 0xc8,
              [](const uint8_t* e) { return e[0xb2] != 0; },
              [](const uint8_t* e) { return e[0x70] == 6 && (e[0xb2] != 4 || e[0x98] == 6); });
        visit("M2", Global(kM2Got), 0x10, 0x80, 0x38, 0x40, 0x80,
              [](const uint8_t* e) { return e[0x61] == 2; }, [](const uint8_t* e) { return e[0x28] == 6; });
        for (const auto& [addr, st] : stuck)
            if (st.reported && !seen.count(addr))
                LOGI(kTag, "map streaming: %s loaded (or no longer wanted) after %.0f s", st.what.c_str(),
                     std::chrono::duration<double>(now - st.since).count());
        int long_missing = 0;
        for (const auto& [addr, st] : seen) long_missing += st.reported;
        if (long_missing)
            LOGW(kTag, "map streaming: %d of %d wanted pieces not loaded, %d of them for 15 s or more", missing, wanted,
                 long_missing);
        stuck.swap(seen);
    }
}

void AreaResCheckStep(uint8_t* self, float dt) {
    using Clock = std::chrono::steady_clock;
    static Clock::time_point since{}, last_probe{};
    static bool failing = false;
    const uint64_t a = *reinterpret_cast<uint64_t*>(self + 0x60);
    const float f1 = **reinterpret_cast<float**>(g_b + kF1Got), f2 = **reinterpret_cast<float**>(g_b + kF2Got);
    const bool ready = Call<bool>(kAreaReady, a, dt, f1, f2);
    Call<void>(kAreaUpdate, a, dt, 1, 1, 0);
    const bool done = ready && Call<bool>(kEntriesDone, a);
    const Clock::time_point now = Clock::now();
    if (done) {
        if (failing) {
            const double s = std::chrono::duration<double>(now - since).count();
            if (s >= 10) LOGW(kTag, "STEP_AreaResCheck passed after %.1f s", s);
        }
        failing = false;
        (*reinterpret_cast<int32_t*>(self + 0xc))++;
        return;
    }
    if (!failing) {
        failing = true;
        since = now;
        last_probe = now - std::chrono::seconds(20);
        return;
    }
    const double s = std::chrono::duration<double>(now - since).count();
    if (s >= 10 && now - last_probe >= std::chrono::seconds(20)) {
        last_probe = now;
        ProbeAreaRes(a, s);
    }
}
}  // namespace

void InstallAreaResProbe() {
    Runtime& rt = dsr::GetRuntime();
    const BuildAddrs* b = nullptr;
    for (const BuildAddrs& x : kBuilds)
        if (rt.main_nso.build_id_hex.rfind(x.build, 0) == 0) b = &x;
    if (!b) return;
    kStep = b->step;
    kM1Got = b->m1, kM2Got = b->m2, kM3Got = b->m3, kM4Got = b->m4, kQueues = b->queues, kF1Got = b->f1, kF2Got = b->f2;
    g_b = rt.main.base();
    // The step's first instructions: str d8,[sp,#-0x30]! / stp x20,x19,[sp,#0x10]; and the callees' entries.
    const struct { uint64_t at; uint32_t insn; } want[] = {
        {kStep, 0xfc1d0fe8}, {kStep + 4, 0xa9014ff4}, {kAreaReady, 0xf81a0ffc}, {kAreaUpdate, 0xd10243ff},
        {kEntriesDone, 0xf9400400}, {kM1Check, 0xa9bb67fa}, {kM2Check, 0xf81b0ff9}, {kM3Check, 0xa9bd57f6},
        {kM4Check, 0xd101c3ff}, {kM1Item, 0xf81a0ffb}, {kM2Item, 0xf81b0ff9}, {kM3Item, 0xa9bd57f6},
        {kEntriesCheck, 0xb98d7008}, {kM1Sub, 0xf81e0ffc}, {kM2Sub, 0xd101c3ff}, {kM3Sub, 0xd101c3ff}};
    for (const auto& w : want)
        if (*reinterpret_cast<const uint32_t*>(g_b + w.at) != w.insn) {
            LOGW(kTag, "area resource probe not installed: main+0x%lx differs", (unsigned long)w.at);
            return;
        }
    std::string err;
    if (rt.main.HookFunction(kStep, reinterpret_cast<void*>(&AreaResCheckStep), &err))
        LOGI(kTag, "area resource probe on STEP_AreaResCheck (main+0x%lx)", (unsigned long)kStep);
    else
        LOGW(kTag, "area resource probe not installed: %s", err.c_str());
    std::thread(StreamWatch).detach();
}

}  // namespace dsr::hle::game
