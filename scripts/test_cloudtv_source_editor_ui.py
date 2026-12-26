"""Drive real mobile and TV source editor listeners with JVM stand-ins for Android widgets."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(os.getenv("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"

# These stand-ins execute input and confirmation callbacks. Device layout and focus
# need separate emulator checks.
VIEWS = r"""
import java.util.*;
import org.json.*;

class Context {}
class MainActivity extends Context {
    int errors;
    int dp(int n){return n;}
    void toast(String message){errors++;}
    LinearLayout vertical(){return new LinearLayout(this);}
}
class MobileTheme {
    int textPrimary;
    static MobileTheme of(Context a){return new MobileTheme();}
}
class InputType {
    static final int TYPE_CLASS_NUMBER=1,TYPE_CLASS_TEXT=2,TYPE_TEXT_FLAG_NO_SUGGESTIONS=4,
            TYPE_TEXT_FLAG_MULTI_LINE=8;
}
class InputFilter { static class LengthFilter extends InputFilter { LengthFilter(int n){} } }
class LinearLayout {
    static final int VERTICAL=1;
    final Context context;
    LinearLayout(Context c){context=c;}
    Context getContext(){return context;}
    void addView(Object v){}
    void removeView(Object v){}
    void setPadding(int l,int r,int t,int b){}
    void setOrientation(int n){}
}
class ScrollView extends LinearLayout {ScrollView(Context c){super(c);}}
class TextView {
    String text;
    TextView(Context c){}
    void setText(String s){text=s;}
    String getText(){return text;}
    void setTextSize(int size){}
    void setTextColor(int color){}
    void setPadding(int l,int r,int t,int b){}
}
class EditText extends TextView {
    static List<EditText> inputs=new ArrayList<>();
    EditText(Context c){super(c);inputs.add(this);}
    void requestFocus(){}
    void setHint(String hint){}
    void setInputType(int n){}
    void setFilters(InputFilter[] filters){}
    void setSingleLine(boolean b){}
}
class Button extends TextView {
    interface Tap {void click(Button v);}
    static Button select;
    Tap tap;
    boolean enabled=true;
    Button(Context c){super(c);}
    void setAllCaps(boolean b){}
    void setEnabled(boolean b){enabled=b;}
    boolean isEnabled(){return enabled;}
    void setOnClickListener(Tap t){tap=t;if("选择已同步影片".equals(text))select=this;}
    void click(){if(enabled)tap.click(this);}
}
interface DialogInterface {int BUTTON_POSITIVE=1;}
class AlertDialog implements DialogInterface {
    interface Choice{void choose(AlertDialog d,int i);}
    interface Cancel{void cancel(AlertDialog d);}
    static final Deque<AlertDialog> visible=new ArrayDeque<>();
    static AlertDialog top(){return visible.getLast();}
    Button ok;
    String[] labels;
    Choice items,negative,positive;
    AlertDialog(Context c){ok=new Button(c);}
    AlertDialog setView(Object v){return this;}
    AlertDialog setTitle(String s){return this;}
    AlertDialog setMessage(String s){return this;}
    AlertDialog setItems(String[] s,Choice action){labels=s;items=action;return this;}
    AlertDialog setNegativeButton(String title,Choice action){negative=action;return this;}
    AlertDialog setPositiveButton(String title,Choice action){positive=action;return this;}
    AlertDialog setOnCancelListener(Cancel callback){return this;}
    AlertDialog show(){visible.add(this);return this;}
    boolean isShowing(){return visible.contains(this);}
    void dismiss(){visible.remove(this);}
    Button getButton(int button){return ok;}
    void preview(){ok.click();}
    void accept(){positive.choose(this,1);dismiss();}
    void back(){if(negative!=null)negative.choose(this,-1);dismiss();}
    void select(String label){
        for(int i=0;i<labels.length;i++)if(labels[i].startsWith(label)){items.choose(this,i);dismiss();return;}
        throw new AssertionError("Missing choice: "+label);
    }
}
class DIALOG extends AlertDialog {
    final MainActivity host;
    DIALOG(MainActivity a){super(a);host=a;}
    Context getContext(){return host;}
}

public class EditorProbe {
    MainActivity a=new MainActivity();
    List<JSONObject> saved=new ArrayList<>();
    AlertDialog top(){return AlertDialog.top();}
    void fill(String... values){
        int base=EditText.inputs.size()-values.length;
        for(int i=0;i<values.length;i++)EditText.inputs.get(base+i).setText(values[i]);
    }
    void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    JSONObject media(int season)throws Exception{
        return new JSONObject().put("mediaId",LibraryWire.uuid()).put("title","Synthetic "+season)
                .put("season",season).put("mediaType","series").put("_rev",2);
    }
    void run()throws Exception{
        JSONObject origin=media(1),target=media(2);
        JSONObject src=new JSONObject().put("sourceId",LibraryWire.uuid()).put("mediaId",origin.getString("mediaId"))
                .put("lineId","line").put("vodId","vod").put("editionId","main").put("status","active").put("_rev",4);
        TEST_STEPS
        check(saved.size()==2,"exactly two confirmed edits");
        JSONObject map=saved.get(0),split=saved.get(1);
        check(map.getString("type").equals("source.map")&&map.getLong("baseRevision")==4,"mapping revision");
        JSONObject segment=map.getJSONObject("mapping").getJSONArray("segments").getJSONObject(0);
        check(segment.getInt("from")==1&&segment.getInt("to")==12&&segment.getInt("season")==1,"mapping range");
        check(split.getString("type").equals("source.split")&&split.getLong("baseRevision")==4,"split revision");
        JSONArray parts=split.getJSONArray("parts");
        check(parts.length()==2&&parts.getJSONObject(1).getString("mediaId").equals(target.getString("mediaId")),"split target");
        check(!saved.toString().contains("Synthetic")&&!saved.toString().contains("_rev"),"local labels leaked");
        System.out.println("PASS "+getClass().getPackage().getName()+" mapping and split dialog workflows");
    }
    public static void main(String[] args)throws Exception{new EditorProbe().run();}
}
"""

MOBILE = """
        List<Runnable> callbacks=new ArrayList<>();
        MobileSourceEditor editor=new MobileSourceEditor(a,src,origin,Collections.singletonList(target),
                (op,done,failed)->{saved.add(op);callbacks.add(done);});
        editor.map();
        AlertDialog form=top();
        fill("12-1 1 1","");form.preview();
        check(top()==form&&a.errors==1&&saved.isEmpty(),"invalid segment was accepted");
        fill("1-12 1 1","");form.preview();top().back();
        check(top()==form&&saved.isEmpty(),"preview cancel persisted");
        form.preview();top().accept();
        check(saved.size()==1&&form.isShowing()&&!form.ok.isEnabled(),"pending edit can submit twice");
        callbacks.get(0).run();
        check(!form.isShowing(),"acknowledged draft remains open");
        editor.split();top().select("按总集号");form=top();
        Button.select.click();top().select("Synthetic 2");
        fill("1-12 1 1","12-24 2 1");form.preview();
        check(top()==form&&saved.size()==1,"overlap accepted");
        fill("1-12 1 1","13-24 2 1");form.preview();
        check(saved.size()==1,"split saved before confirmation");
        top().accept();callbacks.get(1).run();
        check(!form.isShowing(),"confirmed split draft remains open");
"""

TV = """
        TvSourceEditor editor=new TvSourceEditor(a,src,origin,6,Collections.singletonList(target),saved::add);
        editor.editMapping();top().select("添加连续区间");
        AlertDialog form=top();
        fill("12","1","1","1");form.preview();
        check(top()==form&&a.errors==1&&saved.isEmpty(),"invalid segment was accepted");
        fill("1","12","1","1");form.preview();top().select("预览并保存");top().back();
        check(saved.isEmpty(),"preview cancel persisted");
        top().select("预览并保存");top().accept();
        check(saved.size()==1,"mapping confirmation");
        editor.split();top().select("总集号");top().select("填写原影片");
        fill("1","12","1","1");top().preview();
        top().select("选择同版影片");top().select("Synthetic 2");
        form=top();fill("12","24","2","1");form.preview();
        check(top()==form&&saved.size()==1,"overlap accepted");
        fill("13","24","2","1");form.preview();top().select("预览并保存");
        check(saved.size()==1,"split saved before confirmation");
        top().accept();
"""


def run(tv):
    root = ROOT / ("android-tv" if tv else "android-mobile")
    jar = root / "tests/lib/json-20240303.jar"
    package = "com.cloud.movie" + (".tv" if tv else "")
    src = root / "src/main/java" / package.replace(".", "/")
    editor = ("Tv" if tv else "Mobile") + "SourceEditor.java"
    deps = ("TvSourceEdit", "TvSourceEdition") if tv else ("MobileSourceRules", "MobileEpisodeScope")
    # Only replace Android SDK imports. All application statements, calls to the rule
    # engine and dialog handlers are taken verbatim from the edition under test.
    body = (src / editor).read_text("utf8")
    harness = VIEWS.replace("DIALOG", "TvWebsiteDialog" if tv else "MobileWebsiteDialog")
    harness = harness.replace("TEST_STEPS", TV if tv else MOBILE)
    with tempfile.TemporaryDirectory(prefix="source-editor-ui-") as tmp:
        probe = Path(tmp) / "EditorProbe.java"
        probe.write_text("package " + package + ";\n" + harness, "utf8")
        impl = Path(tmp) / editor
        impl.write_text("".join(s for s in body.splitlines(True) if not s.startswith("import android.")), "utf8")
        subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", jar, "-d", tmp,
                        probe, impl, src / "LibraryWire.java", *(src / (dep + ".java") for dep in deps)], check=True)
        subprocess.run([BIN / "java", "-cp", tmp + os.pathsep + str(jar),
                        package + ".EditorProbe"], check=True, timeout=30)


if __name__ == "__main__":
    run(False)
    run(True)
