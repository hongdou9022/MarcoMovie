"""Compile and run pure-JVM MarcoRemote Protocol v1.0 checks for MarcoMovie Android TV."""
from pathlib import Path
import os
import subprocess

ROOT = Path(__file__).resolve().parents[2]
JDK = Path(os.environ.get('MARCOMOVIE_JDK', os.environ.get('JAVA_HOME', 'missing-jdk')))
OUT = ROOT / 'android-tv/build/marco-remote-v1-checks'
OUT.mkdir(parents=True, exist_ok=True)
SRC = ROOT / 'android-tv/src/main/java/com/cloud/movie/tv'
SUFFIX = '.exe' if os.name == 'nt' else ''

SOURCES = [
    SRC / 'MarcoRemoteCodec.java',
    SRC / 'MarcoRemoteCert.java',
    SRC / 'MarcoRemoteServer.java',
    SRC / 'MarcoRemoteMovieModel.java',
    ROOT / 'android-tv/tests/MarcoRemoteProtocolV1Checks.java',
]

subprocess.run(
    [
        str(JDK / 'bin' / ('javac' + SUFFIX)),
        '-encoding', 'UTF-8',
        '-source', '8', '-target', '8', '-Xlint:-options',
        '-d', str(OUT),
        *map(str, SOURCES),
    ],
    cwd=ROOT,
    check=True,
)
subprocess.run(
    [
        str(JDK / 'bin' / ('java' + SUFFIX)),
        '-Dfile.encoding=UTF-8',
        '-cp', str(OUT),
        'com.cloud.movie.tv.MarcoRemoteProtocolV1Checks',
    ],
    cwd=ROOT,
    check=True,
)
