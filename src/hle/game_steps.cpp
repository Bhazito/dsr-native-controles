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
#include <string>
#include <vector>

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
};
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
        ForChunks(heap, heap_size, 0, [&](uintptr_t at, const uint8_t* p, size_t n) {
            for (size_t i = 0; i + 8 <= n; i += 8) {
                uint64_t v;
                memcpy(&v, p + i, 8);
                if (v != c.vtable) continue;
                uint64_t f[12] = {};
                if (!Read(at + i, f, sizeof f)) continue;
                const int step = int32_t(f[1] >> 32);  // +0xc
                const char* name = step >= 0 && size_t(step) < c.steps.size() ? c.steps[size_t(step)].c_str()
                                   : c.steps.empty()                            ? "(this build has no step names)"
                                                                                : "(out of range)";
                LOGW(kTag, "%s @0x%lx: step %d %s | +0x00..0x58: %016llx %016llx %016llx %016llx %016llx %016llx "
                           "%016llx %016llx %016llx %016llx %016llx %016llx",
                     c.name, (unsigned long)(at + i), step, name, (unsigned long long)(f[0] - base),
                     (unsigned long long)f[1], (unsigned long long)f[2], (unsigned long long)f[3],
                     (unsigned long long)f[4], (unsigned long long)f[5], (unsigned long long)f[6],
                     (unsigned long long)f[7], (unsigned long long)f[8], (unsigned long long)f[9],
                     (unsigned long long)f[10], (unsigned long long)f[11]);
                if (++found >= 6) return false;
            }
            return true;
        });
        if (!found) LOGW(kTag, "%s: no object in the guest heap (not loading a map through it)", c.name);
    }
}

}  // namespace dsr::hle::game
