#pragma once
// The game's map-loading state machine (MoveMapStep) and network check, logged with the stalled-loading dumps:
// which step a stuck loading screen sits in (game_steps.cpp).
namespace dsr::hle::game {
void LogLoadingSteps();
// Before the game runs (1.0.3: builds df3766a2, 6569410c): logs why STEP_AreaResCheck keeps failing, if it does
// (issue #134), and starts the map streaming watch (map pieces wanted and not loaded for 15 s; issue #85).
void InstallAreaResProbe();
}
