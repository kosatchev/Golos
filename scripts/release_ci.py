#!/usr/bin/env python3
"""Compatibility entry for immutable tags whose workflows use scripts/release_ci.py."""
from pathlib import Path
import runpy
import sys


def output_alias(source, destination):
    """Old workflow paths resolve to the same canonical bundle, never a copy."""
    legacy = source / 'app/build/outputs/releases'
    destination.mkdir(parents=True, exist_ok=True)
    if legacy.is_symlink():
        if legacy.resolve() != destination.resolve():
            raise ValueError('Legacy output alias points to an unrelated directory')
        return
    if legacy.exists():
        if any(legacy.iterdir()):
            raise ValueError('Refusing to replace nonempty legacy release output')
        legacy.rmdir()
    legacy.parent.mkdir(parents=True, exist_ok=True)
    legacy.symlink_to(destination.resolve(), target_is_directory=True)


def main():
    implementation = Path(__file__).resolve().parents[1] / 'tools/release_ci.py'
    controller = runpy.run_path(str(implementation), run_name='golos_release_controller')
    controller['main']()
    if len(sys.argv) > 1 and sys.argv[1] in {'prepare', 'checkout'}:
        source = controller['ROOT']
        output_alias(source, controller['release_directory'](source))


if __name__ == '__main__':
    main()
