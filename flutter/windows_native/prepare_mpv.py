"""Build-local media_kit_video Windows integration. Never patch the pub cache."""
from pathlib import Path
import sys


def section(source, start, end, replacement):
    if source.count(start) != 1 or source.count(end) != 1:
        raise ValueError(f"Review media_kit_video Windows integration near {start}")
    left = source.index(start)
    right = source.index(end, left)
    return source[:left] + replacement + source[right:]


def prepare(src: Path, dst: Path):
    if src.resolve() == dst.resolve() or src.resolve() in dst.resolve().parents:
        raise ValueError("Expected an independent build directory")
    files = {p.name: p.read_text(encoding="utf-8")
             for p in src.iterdir() if p.suffix in (".cc", ".h")}
    # Avoid detached workers reordering Create / SetSize / Dispose. A separate
    # queue is required because the constructor waits for the render worker.
    manager = files["video_output_manager.cc"]
    if (manager.count("}).detach();") != 3 or
            manager.count("std::thread([=]()") != 3 or
            files["video_output_manager.h"].count("  std::mutex mutex_") != 1):
        raise ValueError("Review media_kit_video manager lifecycle")
    files["video_output_manager.h"] = files["video_output_manager.h"].replace(
        "  std::mutex mutex_", "  ThreadPool commands_{1};\n  std::mutex mutex_")
    files["video_output_manager.cc"] = (
        manager.replace("std::thread([=]()", "commands_.Post([=]()")
        .replace("}).detach();", "});")
        .replace("VideoOutputManager::~VideoOutputManager() {",
                 "VideoOutputManager::~VideoOutputManager() {\n  commands_.Post([]() {}).wait();"))
    angle = files["angle_surface_manager.h"]
    files["angle_surface_manager.h"] = angle.replace(
        "#include <functional>", '#include <functional>\n#include "mpv_surfaces.h"').replace(
        "  void SwapBuffers();", '#include "mpv_surfaces.inc"\n  void SwapBuffers();').replace(
        "void Draw(std::function<void()> callback);", "bool Draw(std::function<bool()> callback);")
    cc = files["angle_surface_manager.cc"]
    # ANGLE uses the pbuffer as a render target. Do not also bind it as a
    # sampled GL texture, or leave a texture allocated on every resize.
    tail = "  glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);"
    cc = section(cc, "  GLuint t;", tail, "").replace(tail, "  SetupFrames(buffer_attributes);")
    cc = section(cc, "  if (release_context) {",
                 "    if (display_ != EGL_NO_DISPLAY && context_ != EGL_NO_CONTEXT) {",
                 """  if (display_ != EGL_NO_DISPLAY && context_ != EGL_NO_CONTEXT) MakeCurrent(false);
  DropExtras();
  frames_.reset();
  if (release_context) {
""")
    cc = cc.replace("    eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, context_);\n", "")
    # Draw and Read only run on the serial render worker. Publish after
    # glFinish, never expose a texture still being written to by ANGLE.
    cc = section(cc, "void ANGLESurfaceManager::Draw(", "void ANGLESurfaceManager::Read()", """
bool ANGLESurfaceManager::Draw(std::function<bool()> callback) {
  const int slot = direct_ ? frames_->Next() : 0;
  const auto target = slot ? extras_[slot - 1] : surface_;
  if (!eglMakeCurrent(display_, target, target, context_)) return false;
  const bool rendered = callback();
  if (rendered) SwapBuffers();
  MakeCurrent(false);
  if (!rendered) return false;
  if (!direct_) Read();
  frames_->Publish(slot);
  return true;
}

""")
    files["angle_surface_manager.cc"] = cc
    header = section(files["video_output.h"], "  // For preventing any asynchronous",
                     "  // Public notifier.", """
  std::atomic<bool> destroyed_{false};
  std::atomic<bool> render_pending_{false};
  std::shared_ptr<flutter::TextureVariant> registration_;
  std::unique_ptr<ANGLESurfaceManager> surface_manager_;
  std::shared_ptr<uint8_t[]> pixel_buffer_;
  FlutterDesktopPixelBuffer software_frame_{};
  void RetireTexture();

""")
    header = header.replace("#include <optional>", "#include <atomic>\n#include <optional>")
    files["video_output.h"] = header.replace(
        "pixel_buffer_textures_.at(texture_id_)->", "software_frame_.")
    output = section(files["video_output.cc"], "VideoOutput::~VideoOutput()",
                     "void VideoOutput::Render()", '#include "mpv_output.inc"\n\n')
    output = section(output, "void VideoOutput::Resize(", "int64_t VideoOutput::GetVideoWidth()", "")
    output = output.replace("pixel_buffer_textures_.at(texture_id_)->", "software_frame_.")
    output = output.replace("mpv_node params;", "mpv_node params{};")
    output = output.replace("return height / width * SW_RENDERING_MAX_WIDTH;",
                            "return height * SW_RENDERING_MAX_WIDTH / width;")
    output = output.replace("return width / height * SW_RENDERING_MAX_HEIGHT;",
                            "return width * SW_RENDERING_MAX_HEIGHT / height;")
    # Never publish a hardware surface when GL initialization failed.
    output = output.replace("if (!is_hardware_acceleration_enabled) {",
                            "if (!is_hardware_acceleration_enabled) {\n"
                            "      surface_manager_.reset();")
    output = output.replace("  texture_update_callback_ = callback;\n"
                            "  texture_update_callback_(texture_id_, GetVideoWidth(), GetVideoHeight());",
                            "  thread_pool_ref_->Post([this, callback]() {\n"
                            "    texture_update_callback_ = callback;\n"
                            "    texture_update_callback_(texture_id_, GetVideoWidth(), GetVideoHeight());\n"
                            "  }).get();")
    # Give libmpv time to queue GPU work before its target presentation
    # time. The default render API still waits for the audio clock.
    output = output.replace('"video-timing-offset", "0"', '"video-timing-offset", "0.008"')
    output = output.replace("surface_manager_->Draw([&]() {", "if (!surface_manager_->Draw([&]() {")
    output = output.replace("mpv_render_context_render(render_context_, params);\n      });",
                            """return mpv_render_context_render(render_context_, params) >= 0;
      })) {
        marco_frames::Failed();
        return;
      }
      marco_frames::Rendered(surface_manager_->Direct());""")
    if ("marco_frames::Rendered" not in output or "textures_.at" in output
            or "SetupFrames(buffer_attributes);" not in cc
            or "mpv_surfaces.inc" not in files["angle_surface_manager.h"]
            or '"video-timing-offset", "0.008"' not in output):
        raise ValueError("Unsupported media_kit_video source layout")
    files["video_output.cc"] = output
    dst.mkdir(exist_ok=True, parents=True)
    for name, content in files.items():
        target = dst / name
        if not target.exists() or target.read_text(encoding="utf-8") != content:
            target.write_text(content, encoding="utf-8")


def prepare_mdk(src: Path, dst: Path):
    """Reuse a healthy device and copy frames only on first acquisition."""
    cpp = (src / "fvp_plugin.cpp").read_text(encoding="utf-8")
    edits = [
        ('#include "fvp_plugin.h"', '#include "fvp_plugin.h"\n#include "mpv_frames.h"'),
        ('    mutex mtx;', '    bool fresh = false;\n    mutex mtx;'),
        ('                ctx->CopyResource(tex.Get(), rt.Get());\n                ctx->Flush();',
         '''                if (fresh) {
                    ctx->CopyResource(tex.Get(), rt.Get());
                    ctx->Flush();
                    fresh = false;
                    marco_frames::Acquired();
                }'''),
        ('            renderVideo();',
         '''            if (renderVideo() < 0) return;
            fresh = true;
            marco_frames::Produced();'''),
        ('      MS_WARN(D3D11CreateDevice(',
         '''      if (!dev_ || FAILED(dev_->GetDeviceRemovedReason())) {
          MS_WARN(D3D11CreateDevice('''),
        ('&dev_, nullptr, &ctx_));', '&dev_, nullptr, &ctx_));\n      }'),
    ]
    for old, new in edits:
        if cpp.count(old) != 1:
            raise ValueError(f"Review Windows fvp integration near {old}")
        cpp = cpp.replace(old, new)
    target = dst / "fvp_plugin.cpp"
    if not target.exists() or target.read_text(encoding="utf-8") != cpp:
        target.write_text(cpp, encoding="utf-8")


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
    if len(sys.argv) == 4:
        prepare_mdk(Path(sys.argv[3]), Path(sys.argv[2]))
