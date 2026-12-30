"""Verify managed history's zero-source branch stays recoverable without re-enabling manual import."""
from pathlib import Path
r=Path(__file__).resolve().parents[1];platform=r.name.removeprefix('android-');s=(r/'src/main/java/com/cloud/movie/tv/CatalogScreen.java').read_text('utf8');text='当前没有可用的网站线路';assert text in s,'managed empty-history source view still points to manual import'
s=' '.join(s.split()).replace('( ', '(')
i=s.index(text);part=s[max(0,i-500):s.index('return;',i)+7];assert 'e.site.startsWith("ct@")' in part
assert 'setNegativeButton("保留记录", null)' in part and 'setPositiveButton("刷新网站订阅"' in part
assert ('CloudTvMobilePanel' if platform=='mobile' else 'CloudTvTvReceiver')+'.refresh(a, true)' in part
assert not any(k in part for k in ['importConfig','removeHistory','clearHistory','delete(','.putString('])
print('PASS managed empty history view retains the record and only refreshes website subscriptions')
