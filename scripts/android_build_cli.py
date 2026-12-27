"""Validate Android build arguments before loading the SDK or signing settings."""
import argparse
import os

from android_package_names import SPLIT_ABIS

EDITIONS = ('tv', 'mobile', 'all')


class _Once(argparse.Action):
    def __call__(self, parser, namespace, values, option_string=None):
        if getattr(namespace, self.dest) is not None:
            parser.error(f'{option_string} may only be specified once')
        setattr(namespace, self.dest, values)


def parse_build_args(description, argv=None, *, dispatcher=False):
    parser = argparse.ArgumentParser(
        description=description, allow_abbrev=False, formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    if dispatcher:
        parser.add_argument(
            '--edition', action=_Once, choices=EDITIONS,
            help='Edition to build (default: MARCOMOVIE_ANDROID_EDITION or all).',
        )
    parser.add_argument(
        '--abi', action=_Once, type=str.strip, choices=SPLIT_ABIS,
        help='Build one ABI (default: MARCOMOVIE_ABI or both split APKs).',
    )
    args = parser.parse_args(argv)
    # Check environment fallbacks only after help and explicit options have won.
    if args.abi is None:
        args.abi = os.environ.get('MARCOMOVIE_ABI', '').strip()
        if 'MARCOMOVIE_ABI' in os.environ and args.abi not in SPLIT_ABIS:
            parser.error(f'MARCOMOVIE_ABI must be one of: {", ".join(SPLIT_ABIS)}')
    if dispatcher and args.edition is None:
        args.edition = os.environ.get('MARCOMOVIE_ANDROID_EDITION', '').strip().lower() or 'all'
        if args.edition not in EDITIONS:
            parser.error('MARCOMOVIE_ANDROID_EDITION must be tv, mobile or all')
    return args
