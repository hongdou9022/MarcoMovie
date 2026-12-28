// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <memory>
#include <mutex>

// Keep the last acquired texture and the last completed frame out of the
// producer's way. No renderer, EGL context or raw VideoOutput* on the reader.
struct MarcoFrames {
  Microsoft::WRL::ComPtr<ID3D11Texture2D> textures[3];
  HANDLE handles[3]{};
  std::mutex mutex;
  int latest = 0;
  int acquired = 0;
  bool ready = false;

  int Next() {
    std::lock_guard<std::mutex> lock(mutex);
    const int slot = (latest + 1) % 3;
    return slot != acquired ? slot : (slot + 1) % 3;
  }

  void Publish(int index) {
    std::lock_guard<std::mutex> lock(mutex);
    latest = index;
    ready = true;
  }

  int Acquire(bool& fresh) {
    std::lock_guard<std::mutex> lock(mutex);
    fresh = ready;
    ready = false;
    acquired = latest;
    return acquired;
  }
};
