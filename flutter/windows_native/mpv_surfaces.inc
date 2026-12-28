// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Included inside ANGLESurfaceManager. Only the serial render worker calls
// these methods. EGL surfaces are destroyed on that worker. The shared DXGI
// resources live through Flutter's asynchronous unregister callback.
 public:
  bool Direct() const { return direct_; }
  std::shared_ptr<MarcoFrames> Frames() const { return frames_; }

 private:
  std::shared_ptr<MarcoFrames> frames_;
  EGLSurface extras_[2]{EGL_NO_SURFACE, EGL_NO_SURFACE};
  bool direct_ = false;

  void DropExtras() {
    for (auto& extra : extras_) {
      if (extra != EGL_NO_SURFACE) eglDestroySurface(display_, extra);
      extra = EGL_NO_SURFACE;
    }
    direct_ = false;
  }

  // The extra shared image costs 31.6 MiB at UHD. Keep the original copy
  // path for smaller targets and drivers unable to import every surface.
  bool TryDirect(const EGLint* attributes) {
    if (!((width_ >= 3200 && height_ >= 1200) || (height_ >= 3200 && width_ >= 1200)) ||
        GetEnvironmentVariableW(L"MARCOMOVIE_MPV_COPY", nullptr, 0)) return false;
    D3D11_TEXTURE2D_DESC desc{};
    internal_d3d_11_texture_2D_->GetDesc(&desc);
    auto f = std::make_shared<MarcoFrames>();
    f->textures[0] = internal_d3d_11_texture_2D_;
    f->textures[1] = d3d_11_texture_2D_;
    f->handles[0] = internal_handle_;
    f->handles[1] = handle_;
    Microsoft::WRL::ComPtr<IDXGIResource> resource;
    if (FAILED(d3d_11_device_->CreateTexture2D(&desc, nullptr, &f->textures[2])) ||
        FAILED(f->textures[2].As(&resource)) ||
        FAILED(resource->GetSharedHandle(&f->handles[2]))) return false;
    for (int i = 0; i < 2; ++i) {
      extras_[i] = eglCreatePbufferFromClientBuffer(display_,
          EGL_D3D_TEXTURE_2D_SHARE_HANDLE_ANGLE, f->handles[i + 1], config_, attributes);
      if (extras_[i] == EGL_NO_SURFACE ||
          !eglMakeCurrent(display_, extras_[i], extras_[i], context_)) return false;
    }
    if (!eglMakeCurrent(display_, surface_, surface_, context_)) return false;
    frames_ = std::move(f);
    return true;
  }

  void SetupFrames(const EGLint* attributes) {
    direct_ = TryDirect(attributes);
    if (!direct_) {
      MakeCurrent(false);
      DropExtras();
      frames_ = std::make_shared<MarcoFrames>();
      frames_->textures[0] = d3d_11_texture_2D_;
      frames_->handles[0] = handle_;
    }
  }
