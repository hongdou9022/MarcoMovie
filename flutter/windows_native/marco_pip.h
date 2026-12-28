// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include <algorithm>
#include <windows.h>
#include <flutter_windows.h>

// Use the existing HWND and video texture. WINDOWPLACEMENT keeps normal,
// maximized and multi-monitor restoration in native coordinates.
class MarcoPictureInPicture {
 public:
  bool active() const { return active_; }

  bool Enter(HWND window) {
    if (active_) return true;
    placement_.length = sizeof(placement_);
    MONITORINFO monitor{};
    monitor.cbSize = sizeof(monitor);
    if (!::GetWindowPlacement(window, &placement_) ||
        !::GetMonitorInfoW(::MonitorFromWindow(window, MONITOR_DEFAULTTONEAREST),
                           &monitor)) return false;
    topmost_ = (::GetWindowLongPtrW(window, GWL_EXSTYLE) & WS_EX_TOPMOST) != 0;
    active_ = true;
    if (::IsZoomed(window)) ::ShowWindow(window, SW_RESTORE);
    const int dpi = static_cast<int>(FlutterDesktopGetDpiForHWND(window));
    const int margin = ::MulDiv(20, dpi, 96);
    const RECT& area = monitor.rcWork;
    const int w = (std::min)(::MulDiv(432, dpi, 96),
                             static_cast<int>(area.right - area.left) - margin * 2);
    const int h = ::MulDiv(w, 9, 16);
    if (::SetWindowPos(window, HWND_TOPMOST, area.right - margin - w,
                       area.bottom - margin - h, w, h, SWP_NOACTIVATE)) return true;
    Leave(window);
    return false;
  }

  bool Leave(HWND window) {
    if (!active_) return true;
    const BOOL z = ::SetWindowPos(window, topmost_ ? HWND_TOPMOST : HWND_NOTOPMOST,
                                 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE);
    const BOOL placed = ::SetWindowPlacement(window, &placement_);
    if (z && placed) active_ = false;
    return !active_;
  }

 private:
  bool active_ = false;
  bool topmost_ = false;
  WINDOWPLACEMENT placement_{};
};
