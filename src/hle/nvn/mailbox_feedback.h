#pragma once

#include <algorithm>

namespace dsr::hle::nvn {

// Display timing arrives a few frames after submission. After a fast correction,
// don't steer again from frames already in flight when it was made.
struct MailboxFeedback {
    struct Step {
        double error_ms;
        double correction_ms;
        bool suppressed;
    };
    int cooldown = 0;

    Step Update(double refresh_ms, double aim_ms, double margin_ms, bool early) {
        const double error = margin_ms - aim_ms;
        const double limit = std::min(3.0, 0.18 * refresh_ms);
        double move = 0;
        if (early) {
            // Follow the earlier refresh without advancing a whole margin at once.
            move = std::clamp(error, -limit, 0.0);
        } else if (margin_ms < 0.2 * refresh_ms) {
            move = -limit;
        } else if (margin_ms > std::min(0.95 * refresh_ms, aim_ms + 0.3 * refresh_ms)) {
            move = limit;
        }
        if (cooldown > 0) {
            --cooldown;
            return {0, 0, move != 0};
        }
        if (move != 0) {
            cooldown = 3;
            return {0, move, false};
        }
        return {error, 0, false};
    }
};

}  // namespace dsr::hle::nvn
