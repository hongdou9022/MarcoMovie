"""AL12 baseline observation only; no proposed thresholds or mutation/resume decisions are implemented."""
from pathlib import Path
import json,os,subprocess,tempfile
root=Path(__file__).resolve().parents[3];docs=Path(__file__).resolve().parent
cases=json.loads((docs/'al12-samples.json').read_text('utf8'))
def j(s):return json.dumps(s,ensure_ascii=False)
for platform in ['mobile','tv']:
    classes=(root/('android-'+platform)/'build/classes').resolve()
    if not (classes/'com/pilipala/marcomovie/SearchResultIdentity.class').is_file():
        raise SystemExit('Build android-'+platform+' first.')
    with tempfile.TemporaryDirectory() as temp:
        p=Path(temp);g=p/'com/pilipala/marcomovie';g.mkdir(parents=True)
        def write(n,x):(g/(n+'.java')).write_text('package com.pilipala.marcomovie;\n'+x,'utf8')
        rows=[]
        for c in cases:
            hits=','.join('v('+','.join(j(str(hit[k])) for k in ['title','year','doubanId','tmdbSeriesId'])+')' for hit in c['hits'])
            eps=','.join(j(s) for s in c['line'])
            rows.append('row('+j(c['case'])+',new Cms.Video[]{'+hits+'},'+j(c['currentEpisode'])+',new String[]{'+eps+'});')
        write('Probe','''import java.util.*; class Probe {
        static Cms.Video v(String t,String y,String d,String m){Cms.Video v=new Cms.Video();v.title=t;v.year=y;v.doubanId=d;try {v.getClass().getField("tmdbSeriesId").set(v,m);} catch(NoSuchFieldException absent){} catch(IllegalAccessException e){throw new RuntimeException(e);}return v;}
        static void row(String id,Cms.Video[] h,String old,String[] ep){String k=PlaybackLineSelection.episodeKey(old);int n=0;for(String e:ep)if(!k.isEmpty()&&k.equals(PlaybackLineSelection.episodeKey(e)))n++;System.out.println(id+" "+SearchResultIdentity.group(Arrays.asList(h),x->x).size()+" "+n);}
        public static void main(String[] args){'''+''.join(rows)+'}}')
        cp=os.pathsep.join([temp,str(classes),str(root/("android-"+platform)/"tests/lib/json-20240303.jar")])
        subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',temp,str(g/'Probe.java')],check=True)
        out=subprocess.check_output(['java','-cp',cp,'com.pilipala.marcomovie.Probe'],text=True)
        print(platform+' case / current number of search groups / matching explicit episode keys');print(out,end='')
