// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <d3d11.h>
#include <wrl/client.h>
#include <string>
#pragma comment(lib, "d3d11.lib")

// Query the default hardware device used by the Windows renderers. Dedicated
// video memory alone is not a reliable way to identify a UMA adapter.
extern "C" __declspec(dllexport) const wchar_t* MarcoWindowsAdapter() {
  using Microsoft::WRL::ComPtr;
  static const std::wstring result = []() -> std::wstring {
    ComPtr<ID3D11Device> device;
    D3D_FEATURE_LEVEL level{};
    if (FAILED(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, 0,
        nullptr, 0, D3D11_SDK_VERSION, &device, &level, nullptr))) return {};
    ComPtr<IDXGIDevice> dxgi;
    ComPtr<IDXGIAdapter> adapter;
    DXGI_ADAPTER_DESC desc{};
    if (FAILED(device.As(&dxgi)) || FAILED(dxgi->GetAdapter(&adapter)) ||
        FAILED(adapter->GetDesc(&desc))) return {};
    D3D11_FEATURE_DATA_D3D11_OPTIONS2 options{};
    const bool known = SUCCEEDED(device->CheckFeatureSupport(
        D3D11_FEATURE_D3D11_OPTIONS2, &options, sizeof(options)));
    MEMORYSTATUSEX memory{};
    memory.dwLength = sizeof(memory);
    GlobalMemoryStatusEx(&memory);
    UINT formats = 0;
    device->CheckFormatSupport(DXGI_FORMAT_R16G16B16A16_FLOAT, &formats);
    constexpr UINT required = D3D11_FORMAT_SUPPORT_RENDER_TARGET |
                              D3D11_FORMAT_SUPPORT_SHADER_SAMPLE;
    return std::to_wstring(level >> 12) + L"|" +
        std::to_wstring(known ? (options.UnifiedMemoryArchitecture ? 1 : 0) : -1) + L"|" +
        std::to_wstring(desc.DedicatedVideoMemory >> 20) + L"|" +
        std::to_wstring(memory.ullTotalPhys >> 20) + L"|" +
        std::to_wstring((formats & required) == required ? 1 : 0) + L"|" +
        desc.Description;
  }();
  return result.c_str();
}
