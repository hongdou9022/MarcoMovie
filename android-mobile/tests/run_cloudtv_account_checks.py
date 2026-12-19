"""Run the production android-mobile authorization-origin parser without Android or network."""
import os, pathlib, subprocess, tempfile
root = pathlib.Path(__file__).resolve().parents[1]
jdk = pathlib.Path(os.environ['JAVA_HOME']) / 'bin'
with tempfile.TemporaryDirectory() as work:
    subprocess.run([str(jdk / 'javac'), '-encoding', 'UTF-8', '-d', work, str(root / 'src/main/java/com/pilipala/marcomovie/MobileAccountOrigin.java'), str(root / 'tests/CloudTvOriginChecks.java')],check=True)
    subprocess.run([str(jdk / 'java'), '-cp', work, 'com.pilipala.marcomovie.CloudTvOriginChecks'],check=True)
