from pathlib import Path
import os, subprocess
root=Path(__file__).resolve().parents[2]
jdk=Path(os.environ.get('MARCOMOVIE_JDK',os.environ.get('JAVA_HOME','missing-jdk')))
suffix='.exe' if os.name=='nt' else ''
out=root/'android-tv/build/update-checks';out.mkdir(parents=True,exist_ok=True)
sources=[root/'android-tv/src/main/java/com/cloud/movie/tv'/name for name in ['UpdatePolicy.java','TvLayoutPolicy.java']]
subprocess.run([str(jdk/('bin/javac'+suffix)),'-encoding','UTF-8','-d',str(out),*map(str,sources),str(root/'android-tv/tests/UpdateLayoutChecks.java')],check=True)
subprocess.run([str(jdk/('bin/java'+suffix)),'-cp',str(out),'com.cloud.movie.tv.UpdateLayoutChecks'],check=True)
jar=Path(os.environ.get('MARCOMOVIE_JSON_JAR') or root/'android-tv/tests/lib/json-20240303.jar')
subprocess.run([str(jdk/('bin/javac'+suffix)),'-encoding','UTF-8','-source','8','-target','8','-Xlint:-options','-cp',str(out)+os.pathsep+str(jar),'-d',str(out),str(root/'android-tv/src/main/java/com/cloud/movie/tv/UpdateRelease.java'),str(root/'android-tv/src/main/java/com/cloud/movie/tv/ReleaseNotesFormatter.java'),str(root/'android-tv/tests/UpdateEditionChecks.java')],check=True)
subprocess.run([str(jdk/('bin/java'+suffix)),'-cp',str(out)+os.pathsep+str(jar),'com.cloud.movie.tv.UpdateEditionChecks'],check=True)
