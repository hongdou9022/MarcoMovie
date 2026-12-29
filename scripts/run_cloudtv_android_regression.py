# SPDX-License-Identifier: GPL-3.0-only
"""Run CloudTV host checks from a shallow checkout, without a device or user account."""

from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]


def commands():
    for edition in ("mobile", "tv"):
        tests = f"android-{edition}/tests"
        yield (f"{tests}/run_danmu_checks.py",)
        for scenario in ("match", "playback", "provider", "runtime", "ct46", "ct56"):
            yield (f"{tests}/run_{edition}_danmu_{scenario}_checks.py",)
        yield (f"{tests}/run_{edition}_request_scope_checks.py",)
        yield (f"{tests}/run_{edition}_search_stats_checks.py",)
        yield (f"{tests}/run_global_search_checks.py",)
        yield ("scripts/test_cloudtv_identity.py", edition)
        yield (f"{tests}/run_viewing_refresh_checks.py",)
        yield (f"{tests}/run_viewing_webdav_boundary_checks.py",)
    for check in (
        "mobile_danmu_ct41", "mobile_danmu_ct100", "inline_danmu_feedback",
        "mobile_plugin_danmaku", "mobile_vod_recovery", "mobile_flight_episode", "mobile_player_handoff",
    ):
        yield (f"android-mobile/tests/run_{check}_checks.py",)
    for check in (
        "tv_danmu_render", "tv_danmu_ct101", "tv_playback_pressure",
        "tv_rebuffer_pause", "tv_buffer_recovery", "tv_home_remote", "tv_traffic_io",
        "tv_audio_stall", "tv_segment_renewal", "tv_player_page", "tv_output_watchdog", "decoder",
    ):
        yield (f"android-tv/tests/run_{check}_checks.py",)
    yield ("android-tv/tests/run_tv_playback_diagnostics_checks.py", "--host-only")
    # The danmu JVM checks above fetch and verify each project's pinned JSON jar.
    for check in (
        "player_lifecycle", "persistence", "projection", "viewing_choices",
        "viewing_replay", "favorite_removal",
    ):
        yield (f"scripts/test_cloudtv_{check}.py",)


def main():
    failures = []
    cases = list(commands())
    for case in cases:
        name = " ".join(case)
        print(f"--- {name}", flush=True)
        result = subprocess.run([sys.executable, "-B", "-X", "utf8", *case], cwd=ROOT)
        if result.returncode:
            failures.append(name)
    print(f"Passed {len(cases) - len(failures)}/{len(cases)} host checks")
    for failure in failures:
        print(f"FAILED {failure}", file=sys.stderr)
    return int(bool(failures))


if __name__ == "__main__":
    raise SystemExit(main())
