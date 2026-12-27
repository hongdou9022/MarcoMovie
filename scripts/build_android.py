"""Dispatcher for the completely independent Android TV and Android Mobile builds.

Prefer invoking the dedicated scripts directly:
  python -X utf8 scripts/build_android_tv.py      # Android TV (android-tv/)
  python -X utf8 scripts/build_android_mobile.py  # Android Mobile (android-mobile/)
"""
from android_build_cli import parse_build_args


def main(argv=None):
    args = parse_build_args(__doc__, argv, dispatcher=True)
    if args.edition in ('tv', 'all'):
        import build_android_tv
        build_android_tv.main(args.abi)
    if args.edition in ('mobile', 'all'):
        import build_android_mobile
        build_android_mobile.main(args.abi)


if __name__ == '__main__':
    main()
else:
    # Keep the probe imports without loading signing properties for CLI help.
    from android_build_common import ANDROID, DIST, ENV, JDK, ROOT, SDK, exe, run  # noqa: F401

    BUILD = ROOT / 'android-tv/build'
