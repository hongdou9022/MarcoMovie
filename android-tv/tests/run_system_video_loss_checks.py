"""Dispatch Android 805 exactly once, even if the decoder also reports an error."""
from pathlib import Path
import subprocess
import tempfile

source = (Path(__file__).resolve().parents[1] / "src/main/java/com/pilipala/marcomovie/SystemPlayer.java").read_text("utf8")
assert "INFO_VIDEO_NOT_PLAYING = 805;" in source
assert "if (released || videoFailed) return true;" in source
start = source.index("if (what == INFO_VIDEO_NOT_PLAYING")
body = source[start:source.index("if (what == MediaPlayer.", start)]
with tempfile.TemporaryDirectory() as temp:
    path = Path(temp) / "SystemPlayer.java"
    path.write_text("""
class SystemPlayer {
    static final int INFO_VIDEO_NOT_PLAYING=805;
    static class Native {
        boolean playing=true;
        boolean isPlaying(){return playing;}
        void pause(){playing=false;}
    }
    interface Listener { void onError(SystemPlayer p,int what,int extra); }
    Native nativePlayer=new Native();
    boolean prepared=true,videoFailed;
    int errors;
    Listener errorListener=(p,w,e)->{if(w!=805||e!=-38) throw new AssertionError();errors++;};
    String lastError;
    boolean info(Native player,int what,int extra){
""" + body + """
        return false;
    }
    public static void main(String[] args){
        SystemPlayer p=new SystemPlayer();
        if(p.info(p.nativePlayer,804,-38)||p.info(new Native(),805,-38))throw new AssertionError();
        if(!p.info(p.nativePlayer,805,-38)||!p.info(p.nativePlayer,805,-38))throw new AssertionError();
        if(p.nativePlayer.playing||p.errors!=1||!p.videoFailed)throw new AssertionError();
    }
}
""",encoding="utf8")
    subprocess.run(["java","-Dfile.encoding=UTF-8",str(path)],check=True)
print("PASS video-only decoder loss")
