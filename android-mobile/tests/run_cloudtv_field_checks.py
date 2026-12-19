"""Offline JVM regression against this edition's production field-level merge journal."""
import os,pathlib,tempfile,subprocess
root=pathlib.Path(__file__).resolve().parents[1];jdk=pathlib.Path(os.environ['JAVA_HOME'])/'bin'
jar=root/'tests/lib/json-20240303.jar'
with tempfile.TemporaryDirectory() as w:
    subprocess.run([str(jdk/'javac'),'-encoding','UTF-8','-cp',str(jar),'-d',w,str(root/'src/main/java/com/pilipala/marcomovie/MobilePreferenceQueue.java'),str(root/'tests/CloudTvFieldChecks.java')],check=True)
    subprocess.run([str(jdk/'java'),'-cp',os.pathsep.join([w,str(jar)]),'com.pilipala.marcomovie.CloudTvFieldChecks'],check=True)
