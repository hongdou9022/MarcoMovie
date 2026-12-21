"""Check the production TV polling policy on the JVM and its lifecycle integration."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
source = (root / 'android-tv/src/main/java/com/pilipala/marcomovie/CloudTvTvReceiver.java').read_text('utf-8')
start = source.index('    static final class PollPolicy {')
opening = source.index('{', start)
depth = 1
end = opening + 1
while depth:
    if source[end] == '{':
        depth += 1
    elif source[end] == '}':
        depth -= 1
    end += 1
policy = source[start:end]
# The policy is compiled from the production source. These checks cover integration
# structure only. Android lifecycle and real network behavior still require device tests.
poll = source[source.index('    private static void poll('):source.index('    private static void offer(')]
assert '"pushes/claim","POST"' in poll
assert '"pairs","GET"' not in poll
assert 'policy.emptyDelay()' in poll and 'policy.errorDelay()' in poll
assert '"pushes/"+p.id+"/renew"' in poll
assert 'scheduled.cancel(false)' in source and 'if(active==a)return;' in source
assert 'if(!valid(a,gen))return;' in poll and 'if(valid(a,gen))later(a,gen,delay)' in poll
assert '"pairs","GET"' in source[source.index('    private static void unpair('):]
assert 'wake(a);return "配对成功"' in source
activity = (root / 'android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java').read_text('utf-8')
assert 'CloudTvTvReceiver.resume(this)' in activity and 'CloudTvTvReceiver.pause(this)' in activity
test = '''
public class PollChecks {
POLICY
    public static void main(String[] args) {
        PollPolicy p=new PollPolicy();
        int[] idle={3000,3000,7000,15000,30000,45000,45000};
        for(int expected:idle) if(p.emptyDelay()!=expected) throw new AssertionError("idle");
        p.reset();
        int[] errors={9000,15000,30000,45000,60000,60000};
        for(int expected:errors) if(p.errorDelay()!=expected) throw new AssertionError("errors");
        if(p.emptyDelay()!=3000 || p.errorDelay()!=9000) throw new AssertionError("recovery");
        p.reset();
        if(p.emptyDelay()!=3000 || p.errorDelay()!=9000) throw new AssertionError("reset");
        System.out.println("PASS TV receiver policy and source integration checks");
    }
}
'''.replace('POLICY', policy)
def java_tool(name):
    home = os.environ.get('JAVA_HOME')
    if home:
        candidate = Path(home) / 'bin' / (name + ('.exe' if os.name == 'nt' else ''))
        if candidate.exists():
            return str(candidate)
    result = shutil.which(name)
    if not result:
        raise RuntimeError('Missing ' + name)
    return result

with tempfile.TemporaryDirectory(prefix='tv-poll-check-') as tmp:
    path = Path(tmp) / 'PollChecks.java'
    path.write_text(test, 'utf-8')
    subprocess.run([java_tool('javac'), '-encoding', 'UTF-8', '-d', tmp, str(path)], check=True)
    subprocess.run([java_tool('java'), '-cp', tmp, 'PollChecks'], check=True)
