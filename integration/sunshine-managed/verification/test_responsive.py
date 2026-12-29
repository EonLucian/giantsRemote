"""Run negotiated feedback and controller tests without a desktop or a network."""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
IPAD = HERE.parents[1] / 'moonlight-ipad' / 'verification'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cc', default=os.environ.get('CC', 'gcc'))
    parser.add_argument('--cxx', default=os.environ.get('CXX', 'g++'))
    opts = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='jrc-responsive-') as scratch:
        for compiler, standard, source in (
                (opts.cc, 'c11', IPAD / 'feedback_test.c'),
                (opts.cxx, 'c++20', HERE / 'link_control_test.cpp')):
            path = Path(scratch) / (source.stem + ('.exe' if os.name == 'nt' else ''))
            subprocess.run([compiler, '-std=' + standard, '-O2', '-Wall', '-Wextra', '-Werror',
                            str(source), '-o', str(path)], check=True)
            subprocess.run([str(path)], check=True)


if __name__ == '__main__':
    main()
