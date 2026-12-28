// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Included in the build-local media_kit_video video_output.cc.
//
// Only the serial MPV worker mutates ANGLE, renders and publishes frames.
// Flutter may still request a retired registration while the replacement
// is being built. Its callback must not look up the current ID or touch this.
#include <array>
#include "mpv_frames.h"

void VideoOutput::RetireTexture() {
  if (!registration_) return;
  auto retired = std::move(registration_);
  const auto id = texture_id_;
  texture_id_ = 0;
  registrar_->texture_registrar()->UnregisterTexture(id, [retired]() {});
}

VideoOutput::~VideoOutput() {
  destroyed_ = true;
  if (render_context_) {
    mpv_render_context_set_update_callback(render_context_, nullptr, nullptr);
  }
  // Drain pending size and render jobs before releasing the GL context.
  thread_pool_ref_->Post([this]() {
    RetireTexture();
    if (render_context_) {
      if (surface_manager_) surface_manager_->MakeCurrent(true);
      mpv_render_context_free(render_context_);
      if (surface_manager_) surface_manager_->MakeCurrent(false);
    }
    surface_manager_.reset();
  }).get();
}

void VideoOutput::NotifyRender() {
  if (destroyed_ || render_pending_.exchange(true)) return;
  thread_pool_ref_->Post([this]() {
    render_pending_ = false;
    if (destroyed_) return;
    CheckAndResize();
    Render();
  });
}

void VideoOutput::Resize(int64_t w, int64_t h) {
  if (w < 1 || h < 1) return;
  RetireTexture();
  if (surface_manager_) {
    surface_manager_->SetSize(static_cast<int32_t>(w), static_cast<int32_t>(h));
    // A shared DXGI handle remains valid only while its owning texture lives.
    auto frames = surface_manager_->Frames();
    auto desc = std::make_shared<std::array<FlutterDesktopGpuSurfaceDescriptor, 3>>();
    for (int i = 0; i < 3; ++i) {
      auto& d = (*desc)[i];
      d.struct_size = sizeof(d);
      d.handle = frames->handles[i];
      d.width = d.visible_width = w;
      d.height = d.visible_height = h;
      d.format = kFlutterDesktopPixelFormatBGRA8888;
      d.release_callback = [](void*) {};
    }
    registration_ = std::make_shared<flutter::TextureVariant>(
        flutter::GpuSurfaceTexture(kFlutterDesktopGpuSurfaceTypeDxgiSharedHandle,
          [frames, desc](auto, auto) {
            bool fresh;
            const auto slot = frames->Acquire(fresh);
            if (fresh) marco_frames::Acquired();
            return &(*desc)[slot];
          }));
  } else {
    software_frame_.width = w;
    software_frame_.height = h;
    software_frame_.buffer = pixel_buffer_.get();
    software_frame_.release_callback = [](void*) {};
    registration_ = std::make_shared<flutter::TextureVariant>(
        flutter::PixelBufferTexture(
          [pixels = pixel_buffer_, frame = software_frame_](auto, auto) {
            return &frame;
          }));
  }
  texture_id_ = registrar_->texture_registrar()->RegisterTexture(registration_.get());
  texture_update_callback_(texture_id_, w, h);
}
