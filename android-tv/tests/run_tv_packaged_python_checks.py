"""Verify TV runtime invalidation and rejection of damaged APK inputs."""
import io
from pathlib import Path
import sys
import warnings
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from build_android_tv import TV_PYTHON_SOURCES, tv_python_stamp


def stamp(runner=b"x=1", base=b"y=1", seed=b"seed", duplicate=False):
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as archive:
        for name, source in zip(TV_PYTHON_SOURCES, (runner, base)):
            if source is not None:
                archive.writestr(name, source)
        if duplicate:
            with warnings.catch_warnings():
                warnings.simplefilter("ignore", UserWarning)
                archive.writestr(TV_PYTHON_SOURCES[0], runner)
    with zipfile.ZipFile(data) as archive:
        return tv_python_stamp(archive, seed)


assert stamp() == stamp()
assert len({stamp(), stamp(runner=b"x=2"), stamp(base=b"y=2"), stamp(seed=b"new")}) == 4
for args in (dict(runner=None), dict(base=None), dict(base=b""), dict(runner=b"x ="), dict(duplicate=True)):
    try:
        stamp(**args)
    except (RuntimeError, SyntaxError):
        continue
    raise AssertionError(args)
print("PASS TV packaged Python stamp and invalid input checks")
