#pragma once

#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace dsr::area {

// IDs match the numbered artwork in assets/areas. Switch map numbers are mAA_BB, encoded here
// as AA * 10 + BB. Shared maps use approximate boundaries based on their MapStudio landmarks.
inline int Scene(int map, float x, float y, float z, bool dark, bool drained) {
    switch (map) {
        case 100: return 6;   // Depths
        case 101:
            if (z > 20 || (z > -42 && y >= 7)) return 5; // Parish, church and Sunlight Altar
            return y < -31 ? 4 : 3; // Lower Burg / Burg
        case 102: return 2;   // Firelink
        case 110: return 15;  // Ariamis
        case 120: return y < -39 ? 11 : 10; // Basin / Garden
        case 121:
            // PvP platforms below the wood, plus the gazebo near the Artorias arena.
            if ((x > 1015 && y < -405 && z < 865) ||
                (x > 1050 && x < 1074 && z > 837 && z < 857 && y > -337)) return 36;
            if (z < 550) return 30; // Sanctuary Garden
            if (z < 610 && x > 936 && x < 1005) return 31; // Sanctuary
            if (y < -462) return 35; // Chasm
            if (y < -429 && z > 870) return 34; // Dungeon
            return z > 862 || (z > 790 && y < -382) ? 33 : 32; // Township / Royal Wood
        case 130: return 22; // Catacombs
        case 131: return 23; // Tomb of the Giants
        case 132: return y < -399 ? 25 : 24; // Ash Lake / Great Hollow
        case 140: return x > -8 ? 8 : 7; // Quelaag / Blighttown
        case 141: return x > 370 && z > 110 ? 27 : 26; // Izalith / Demon Ruins
        case 150: return 12; // Sen's Fortress
        case 151:
            if (y < 84 && x > 375 && std::abs(z - 255) < 24) return 18; // Darkmoon Tomb
            return dark ? 14 : 13;
        case 160:
            if (y < -260) return 21; // Abyss
            if (z < -16 && (x > 105 || z < -35 || x < 10)) return 9; // Valley of Drakes
            return drained ? 20 : 19;
        case 170: return z > 705 || y < 190 ? 17 : 16; // Crystal Cave / Archives
        case 180: return x < 110 ? 28 : 29; // Firelink Altar / Kiln
        case 181: return 1; // Asylum
        default: return 0;
    }
}

inline std::atomic<int> current{0};
constexpr int64_t kFirst = 0x2c0, kSize = 0x60010;

// Read only the slot already transferred by the game. No extra file IO or retained guest pointers.
// Offsets in the Switch slot directory are relative to the payload after its 16-byte prefix.
inline int FromSlot(const void* buffer, size_t size) {
    if (!buffer || size != kSize) return 0;
    const auto* p = static_cast<const uint8_t*>(buffer);
    auto word = [p](size_t off) {
        uint32_t n;
        std::memcpy(&n, p + off, sizeof(n));
        return n;
    };
    if (word(0x10) != 0x41 || p[0x16] > 9) return 0;
    int map = p[0x17] * 10 + p[0x16];
    uint32_t position = word(0x54);
    if (position < 0x5c || position > size - 32) return 0;
    float v[4];
    std::memcpy(v, p + 16 + position, sizeof(v));
    if (v[3] != 1.f) return 0;
    for (int i = 0; i < 3; ++i)
        if (!std::isfinite(v[i]) || std::abs(v[i]) > 10000.f) return 0;

    // Group 1 event bits, MSB first in little-endian words. Blocks start at 2 (m10_00).
    auto flag = [&](unsigned block, unsigned id) {
        uint32_t events = word(0x44);
        size_t offset = 16 + block * 0x500 + (id / 32) * 4;
        return events >= 0x5c && events <= size - offset - 4 &&
               (word(events + offset) & (0x80000000u >> (id % 32))) != 0;
    };
    return Scene(map, v[0], v[1], v[2], map == 151 && flag(14, 400), // 11510400
                 map == 160 && flag(15, 100));                      // 11600100
}
}  // namespace dsr::area
