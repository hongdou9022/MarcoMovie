"""Focused AL14 regression launcher. Produces aggregate counts, never a synthetic device pass."""
from pathlib import Path
import subprocess,os,time,json,sys
root=Path(__file__).resolve().parents[3];lab=root/'build/al14-lab';lab.mkdir(exist_ok=True,parents=True)
groups={'mobile':['run_search_result_identity_checks','run_cloud_episode_match_checks','run_al11_managed_resume_scope_checks','run_inline_library_seek_checks','run_episode_progress_marks_checks','run_playback_line_selection_checks','run_library_poster_checks','run_wave2_android_wire_checks','run_cloudtv_account_checks','run_cloudtv_client_flow_checks','run_cloudtv_snapshot_checks','run_cloudtv_field_checks'], 'tv':['run_search_result_identity_checks','run_cloud_episode_match_checks','run_episode_progress_marks_checks','run_playback_line_selection_checks','run_config_library_checks','run_library_poster_checks','run_tv_episode_metadata_checks','run_wave2_android_wire_checks']}
groups['mobile']+=['run_event_only_progress_checks','run_cloud_sync_checks','run_home_earlier_focus_checks','run_inline_detail_refresh_checks','run_mobile_perf_sync_ux_checks','run_mobile_detail_overhaul_checks']
groups['tv']+=['run_event_only_progress_checks','run_cloudtv_account_checks','run_cloudtv_client_flow_checks','run_cloudtv_snapshot_checks','run_cloudtv_field_checks','run_cloudtv_dialog_ownership_checks','run_cloud_sync_checks','run_home_earlier_focus_checks','run_tv_history_cache_and_speed_checks','run_tv_settings_layout_checks','run_tv_playback_details_checks']
groups['mobile'] += ['run_mobile_source_editor_checks', 'run_mobile_episode_scope_checks', 'run_mobile_scoped_favorite_checks']
groups['tv'] += ['run_tv_source_edit_checks', 'run_tv_source_edition_checks']
out=[]
def test(name,cmd):
 start=time.monotonic()
 with (lab/('al14-regression-'+name+'.log')).open('wb') as log:
  result=subprocess.run(cmd,stdout=log,stderr=subprocess.STDOUT,cwd=root)
 out.append(dict(name=name,code=result.returncode,seconds=round(time.monotonic()-start,2)))
# Keep previous workspaces' recovery results separate when requested.
report_file = 'regression-stability.json' if '--stability' in sys.argv else ('regression-source.json' if '--source' in sys.argv else 'regression.json')
if '--phase2' in sys.argv:
 report_file='regression-phase2.json'
 groups['mobile']+=['run_event_only_outbox_checks','run_mobile_opening_checks']
 groups['tv']+=['run_event_only_outbox_checks','run_tv_opening_batch_checks']
path=root/'docs/client-upgrade/android-library/al14-evidence'/report_file
for k,items in groups.items():
 for it in items:
  p=root/('android-'+k)/'tests'/(it+'.py')
  if p.exists():test(k+'-'+it,[sys.executable,'-X','utf8',str(p)])
  else:out.append({'name':k+'-'+it,'code':None,'reason':'not present in this independent project'})
 test(k+'-al14-identity-39',[sys.executable,'-X','utf8','docs/client-upgrade/android-library/al14-identity-matrix.py',k])
test('scoped-history-both',[sys.executable,'-X','utf8','docs/client-upgrade/android-library/al14-scoped-history.py'])
test('episode-clear-exact-target-both',[sys.executable,'-X','utf8','docs/client-upgrade/android-library/al14-history-clear.py'])
test('native-setting-trigger-filter-both',[sys.executable,'-X','utf8','docs/client-upgrade/android-library/al14-settings-traffic.py'])
test('actual-episode-batch-both',[sys.executable,'-X','utf8','docs/client-upgrade/android-library/al14-episode-transition.py'])
test('passive-policy-both',[sys.executable,'-X','utf8','docs/client-upgrade/android-library/al14-passive-policy.py'])
for name,args in [('public-content',['scripts/check_public_content.py']),('readme-versions',['scripts/sync_readme_versions.py','--check']),('readme-sync',['scripts/test_readme_sync.py'])]:test(name,[sys.executable,'-X','utf8',*args])
test('diff-whitespace',['git','diff','--check'])
report={'type':'focused scripted checks, not device scenarios','passed':sum(v['code']==0 for v in out),'failed':sum(v['code'] not in (None,0) for v in out),'missing':sum(v['code'] is None for v in out),'rows':out}
path.write_bytes(json.dumps(report,indent=2).encode('utf8'));print({k:report[k] for k in ('passed','failed','missing')})
if report['failed'] or report['missing']:sys.exit(1)
