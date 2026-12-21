"""Execute website binding boundary; do not change title heuristics or legacy local playlists."""
from pathlib import Path
import subprocess,tempfile
src=Path(__file__).resolve().parents[1]/'src/main/java/com/pilipala/marcomovie'
detail=(src/'MobileDetailScreen.java').read_text('utf8')
assert detail.count('ViewingLibrary.resumeHistory(a, curSite, v, a.watchHistory())')==3,'All 3 initial/async/late detail paths must use the selected cloud media'
with tempfile.TemporaryDirectory() as td:
    p=Path(td)/'Test.java';p.write_text('''package com.pilipala.marcomovie;
import java.util.*;
class Test{static void ck(boolean v){if(!v)throw new AssertionError();}
public static void main(String[] a){
 Map<String,String> m=new HashMap<>();m.put("A","primary");m.put("B","other");m.put("C","primary");
 ck(ManagedResumeBindings.allowed(m,"A","A"));ck(!ManagedResumeBindings.allowed(m,"A","B"));
 ck(ManagedResumeBindings.allowed(m,"A","C"));ck(!ManagedResumeBindings.allowed(m,"A","D"));
 ck(!ManagedResumeBindings.allowed(m,"D","E"));ck(ManagedResumeBindings.allowed(m,"D","D"));
 ck(!ManagedResumeBindings.allowed(m,"",""));ck(!ManagedResumeBindings.allowed(m,"A",""));
}}''','utf8')
    subprocess.run(['javac','-encoding','UTF-8','-d',td,str(src/'ManagedResumeBindings.java'),str(p)],check=True)
    subprocess.run(['java','-cp',td,'com.pilipala.marcomovie.Test'],check=True)
print('PASS: a managed detail never uses another cloud media bookmark')
