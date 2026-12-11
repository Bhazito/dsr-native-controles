#include "runtime/trophy_guard.h"

#include <cstdio>
#include <mutex>
#include <set>

#include "common/log.h"
#include "common/platform.h"
#include "runtime/builtin_cheats.h"
#include "runtime/cheats.h"
#include "runtime/runtime.h"

namespace dsr::trophies {
namespace {

constexpr const char* kTag = "achievements";
constexpr int64_t kSlotBase = 0x2C0, kSlotSize = 0x60010;
constexpr int kSlots = 10;

std::mutex g_mu;
bool g_loaded = false;
std::set<std::string> g_off;   // "DRAKS0005.sl2 6"
std::string g_file;             // the save file of the character being played
int g_slot = -1;                // its slot; -1: none yet this session
bool g_new_character = false;   // a name was entered: the next slot written is a new character
bool g_cheat_action = false;    // a one-off cheat was used: the character gets marked at its next save
bool g_noticed = false;         // the "trophies are off" notice was shown this session

std::string ListPath() { return dsr::GetRuntime().config.save_dir + "/trophies_off.txt"; }

const char* BaseName(const std::string& p) {
    const size_t s = p.find_last_of('/');
    return s == std::string::npos ? p.c_str() : p.c_str() + s + 1;
}

void Load() {
    if (g_loaded) return;
    g_loaded = true;
    FILE* f = fopen(ListPath().c_str(), "r");
    if (!f) return;
    char line[256];
    while (fgets(line, sizeof(line), f)) {
        std::string s(line);
        while (!s.empty() && (s.back() == '\n' || s.back() == '\r' || s.back() == ' ')) s.pop_back();
        if (!s.empty() && s[0] != '#') g_off.insert(s);
    }
    fclose(f);
}

void Save() {
    const std::string path = ListPath(), tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "w");
    if (!f) {
        LOGW(kTag, "cannot write %s", tmp.c_str());
        return;
    }
    fputs("# Characters (save file, slot) that cheats were used with: no trophies for them.\n", f);
    for (const std::string& s : g_off) fprintf(f, "%s\n", s.c_str());
    fclose(f);
    if (rename(tmp.c_str(), path.c_str()) != 0) LOGW(kTag, "cannot replace %s", path.c_str());
}

bool CheatsOn() {
    if (dsr::cheats::AnyEnabled()) return true;
    if (dsr::cheats::builtin::Supported())
        for (int t = 0; t < dsr::cheats::builtin::kToggles; t++)
            if (dsr::cheats::builtin::Get(t)) return true;
    return false;
}

std::string Key(const std::string& file, int slot) { return file + " " + std::to_string(slot); }

}  // namespace

void NoteSaveAccess(const std::string& path, int64_t off, size_t size, bool write) {
    if (int64_t(size) != kSlotSize || off < kSlotBase || (off - kSlotBase) % kSlotSize != 0) return;
    const int slot = int((off - kSlotBase) / kSlotSize);
    if (slot >= kSlots) return;
    const std::string& dir = dsr::GetRuntime().config.save_dir;
    if (path.compare(0, dir.size(), dir) != 0) return;
    const std::string file = BaseName(path);
    std::lock_guard<std::mutex> lk(g_mu);
    Load();
    if (g_file != file || g_slot != slot) LOGI(kTag, "character being played: %s slot %d", file.c_str(), slot);
    g_file = file;
    g_slot = slot;
    if (!write) return;
    const std::string key = Key(file, slot);
    if (g_new_character) {
        g_new_character = false;
        if (g_off.erase(key)) {
            Save();
            LOGI(kTag, "a new character in %s slot %d: it can get trophies", file.c_str(), slot);
        }
    }
    if ((g_cheat_action || CheatsOn()) && !g_off.count(key)) {
        g_off.insert(key);
        Save();
        LOGI(kTag, "cheats used with the character in %s slot %d: no trophies for it from now on", file.c_str(),
             slot);
    }
    g_cheat_action = false;
}

void NoteNameEntered() {
    std::lock_guard<std::mutex> lk(g_mu);
    g_new_character = true;
}

void NoteCheatAction() {
    std::lock_guard<std::mutex> lk(g_mu);
    g_cheat_action = true;
}

bool Allowed(std::string* why) {
    bool notice = false, ok = true;
    {
        std::lock_guard<std::mutex> lk(g_mu);
        Load();
        if (CheatsOn() || g_cheat_action) {
            ok = false;
            if (why) *why = "a cheat is on";
        } else if (g_slot >= 0 && g_off.count(Key(g_file, g_slot))) {
            ok = false;
            if (why) *why = "cheats were used with this character (" + Key(g_file, g_slot) + ")";
        }
        if (!ok && !g_noticed) notice = g_noticed = true;
    }
    if (notice) dsr::platform::ShowNotice("Trophies are off for this character: cheats were used with it.");
    return ok;
}

}  // namespace dsr::trophies
