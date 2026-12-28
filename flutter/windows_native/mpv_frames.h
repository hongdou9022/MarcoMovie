// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <atomic>
#include <chrono>
#include <cstdint>

// One diagnostic player per process. Flutter acquisitions are not scan-outs.
namespace marco_frames {
static std::atomic<bool> enabled{false};
static std::atomic<int64_t> produced{0}, acquired{0}, last_us{0}, gap_us{0};
static std::atomic<int64_t> direct{0}, copied{0}, long_gaps{0}, errors{0};
inline void Rendered(bool shared) {
  if (!enabled.load(std::memory_order_relaxed)) return;
  ++produced;
  ++(shared ? direct : copied);
}
inline void Failed() {
  if (enabled.load(std::memory_order_relaxed)) ++errors;
}
inline void Produced() {
  if (enabled.load(std::memory_order_relaxed)) ++produced;
}
inline void Acquired() {
  if (!enabled.load(std::memory_order_relaxed)) return;
  ++acquired;
  const auto now = std::chrono::duration_cast<std::chrono::microseconds>(
      std::chrono::steady_clock::now().time_since_epoch()).count();
  const auto last = last_us.exchange(now);
  if (last && now - last > 25000) ++long_gaps;
  if (last && now - last > gap_us.load()) gap_us.store(now - last);
}
extern "C" __declspec(dllexport) int64_t MarcoVideoFrames(int field) {
  switch (field) {
    case 0:
      enabled = false;
      produced = 0;
      acquired = 0;
      last_us = 0;
      gap_us = 0;
      direct = 0;
      copied = 0;
      long_gaps = 0;
      errors = 0;
      enabled = true;
      return 0;
    case 1: return produced.load();
    case 2: return acquired.load();
    case 3: return gap_us.load();
    case 4: return direct.load();
    case 5: return copied.load();
    case 6: return long_gaps.load();
    case 7: return errors.load();
    default: return -1;
  }
}
}  // namespace marco_frames
