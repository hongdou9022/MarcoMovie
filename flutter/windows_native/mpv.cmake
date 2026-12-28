# Keep the hosted package cache untouched. Only replace sources of this build.
get_target_property(mpv_src media_kit_video_plugin SOURCE_DIR)
get_target_property(mpv_files media_kit_video_plugin SOURCES)
get_target_property(mdk_src fvp_plugin SOURCE_DIR)
set(mpv_local "${CMAKE_CURRENT_BINARY_DIR}/marco_mpv")
find_package(Python3 REQUIRED COMPONENTS Interpreter)
# media_kit's 2023 binary only checks display extensions for
# EGL_EXT_device_query. ANGLE exposes it as a client extension, so even a
# healthy D3D11 decoder falls back to downloading and uploading each frame.
# Keep the plugin's libmpv ABI 2 import library, replace only the packaged DLL.
include("${CMAKE_CURRENT_LIST_DIR}/mpv_runtime.cmake")
marco_mpv_runtime(PLUGIN_BUNDLED_LIBRARIES)
execute_process(
  COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_LIST_DIR}/prepare_mpv.py"
          "${mpv_src}" "${mpv_local}" "${mdk_src}"
  RESULT_VARIABLE mpv_prepare_result)
if(NOT mpv_prepare_result EQUAL 0)
  message(FATAL_ERROR "Failed to prepare the Windows MPV renderer")
endif()
file(GLOB mpv_headers CONFIGURE_DEPENDS "${mpv_src}/*.h")
set(mpv_local_files "")
foreach(file IN LISTS mpv_files)
  get_filename_component(name "${file}" NAME)
  list(APPEND mpv_local_files "${mpv_local}/${name}")
  set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${mpv_src}/${name}")
endforeach()
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
  "${CMAKE_CURRENT_LIST_DIR}/prepare_mpv.py" ${mpv_headers})
set_property(TARGET media_kit_video_plugin PROPERTY SOURCES "${mpv_local_files}")
target_include_directories(media_kit_video_plugin PRIVATE "${CMAKE_CURRENT_LIST_DIR}" "${mpv_src}")
get_target_property(mdk_files fvp_plugin SOURCES)
list(REMOVE_ITEM mdk_files "fvp_plugin.cpp")
list(APPEND mdk_files "${mpv_local}/fvp_plugin.cpp")
set_property(TARGET fvp_plugin PROPERTY SOURCES "${mdk_files}")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${mdk_src}/fvp_plugin.cpp")
target_include_directories(fvp_plugin PRIVATE "${CMAKE_CURRENT_LIST_DIR}" "${mdk_src}")
target_sources(media_kit_video_plugin PRIVATE "${CMAKE_CURRENT_LIST_DIR}/windows_adapter.cpp")
