// Compiled in the selected application's package against its real WatchHistory and card merger.
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

public class HistoryQueue implements WatchHistory.Persistence {
    private String rows;
    private final String marker="runtime-checkpoint:8:64000";
    private int saves;
    public synchronized String readRaw(){return rows;}
    public boolean readCorruptedPref(){return false;}
    public void writeState(String next,boolean corrupted){
        if(corrupted || !WatchHistory.atPlaybackBoundary() || !marker.equals(WatchHistory.CURRENT()))
            throw new AssertionError("player release lost the selected start");
        saves++;
        rows=next;
    }
    void verify(int position){
        if(rows.contains(marker))throw new AssertionError("runtime checkpoint leaked into a card");
        for(boolean merge:new boolean[]{false,true}){
            List<WatchHistory.Entry> visible=MERGER.collapseForDisplay(WatchHistory.read(rows),null,merge);
            if(visible.size()!=2 || !"vod".equals(visible.get(0).id) || visible.get(0).resume()!=position
                    || !"free".equals(visible.get(1).id) || visible.get(1).resume()!=27000)
                throw new AssertionError("reopened display and resume disagree "+rows);
        }
    }
    void release(String projected,boolean inline) throws Exception {
        rows=projected;saves=0;
        verify(77000);
        WatchHistory.Entry card=WatchHistory.read(rows).get(0);
        WatchHistory.Entry playing=PLAYING;
        playing.FIELD=marker;
        playing.position=81000;
        playing.updated++;
        Future<String> done;
        synchronized(this){
            done=WatchHistory.enqueueUpsert(this,playing,true);
            // Prevent the storage worker from reaching readRaw until this bookmark is released.
            playing.FIELD=null;
            playing.position=0;
        }
        if(done.get(5,TimeUnit.SECONDS)==null || saves!=1 || !WatchHistory.callOnStorageExecutor(
                () -> WatchHistory.CURRENT()==null && !WatchHistory.atPlaybackBoundary()))
            throw new AssertionError("release snapshot or thread-local cleanup");
        verify(81000);
        System.out.println("PASS CT88 queue "+(inline?"inline":"fullscreen")+" and display "+getClass().getName());
    }
    public static void main(String[] args) throws Exception {
        String rows=new JSONObject(Files.readString(Paths.get(args[0]))).getString("rows");
        new HistoryQueue().release(rows,false);
        // INLINE
    }
}
