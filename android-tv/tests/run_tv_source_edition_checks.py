"""TV host checks use the TV parser and the TV wire implementation."""
from pathlib import Path
from tempfile import TemporaryDirectory
from subprocess import run
from os import pathsep

here = Path(__file__).resolve().parent
sources = here.parent / 'src/main/java/com/pilipala/marcomovie'
json_jar = here / 'lib/json-20240303.jar'
classes = [sources / 'TvSourceEdition.java', sources / 'LibraryWire.java',
           here / 'TvSourceEditionChecks.java']
with TemporaryDirectory(prefix='tv-scope-') as work:
    run(['javac', '-d', work, '-cp', json_jar, '-encoding', 'UTF-8', *classes], check=True)
    run(['java', '-cp', pathsep.join([work, str(json_jar)]),
         'com.pilipala.marcomovie.TvSourceEditionChecks'], check=True)
