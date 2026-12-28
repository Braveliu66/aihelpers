"""Offline student-bundle checks. All API replies and images are synthetic."""
from base64 import b64decode
from datetime import datetime, timezone, timedelta
from pathlib import Path
from urllib.parse import urlsplit, parse_qs
import os
import sys
from playwright.sync_api import sync_playwright, expect

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent / 'student'
shots = Path(__file__).parent / 'shots'
shots.mkdir(exist_ok=True)
clock = datetime.now(timezone(timedelta(hours=8)))

def day(n):
    return (clock + timedelta(days=n)).strftime('%Y-%m-%d')

scope = dict(colleges=[], grades=[])
me = dict(college='海洋学院', grade='2026级', orgs=[dict(id='team',name='蓝湾志愿队')],
          colleges=['海洋学院','理学院'], grades=['2026级','2025级'])

def sample(i, title, kind, nick, place, hour):
    start = day(i+1)
    s = dict(id='A',start=start+'T'+hour+':00',end=start+'T'+str(int(hour)+1).zfill(2)+':00',
             place=place,limit=40,full=i==4,opens='',deadline='',signup='',instructions='现场签到，请提前十分钟到达。')
    sessions = [s]
    if i == 0:
        sessions.append(dict(s,id='B',start=day(5)+'T19:00',end=day(5)+'T20:00',full=True))
    if i == 5:
        sessions = [dict(s,start=day(0)+'T00:00',end=day(0)+'T00:01')]
    credit = dict(type=['culture','volunteer','innovation'][i%3],amount='1',unit=['次','小时','学分'][i%3],
                  label='实践模块',scope=scope,condition='完成签到与总结，以校方最终认定为准。')
    return dict(id='example-'+str(i),title=title,kind=kind,nickname=nick,host=nick,state='published',
                version=1,owned=False,verified=i<3,source='org' if i<3 else 'student',orgId='',
                creditVerified=i==0,visible=scope,eligible=scope,sessions=sessions,benefits=[credit] if i<3 else [],
                link='',note='',avatar='',qr='',poster='',summary='这是合成演示场次，非真实校园活动。')

catalog = [
    sample(0,'海上观星夜 · 把冬季星空带回家','文化艺术','天文与摄影社','蓝湾观景台','19'),
    sample(1,'一小时海岸清洁行动','志愿服务','蓝湾志愿队','东门集合','09'),
    sample(2,'纸上造船 · 结构设计挑战','创新创业','创客空间','实践楼 203','14'),
    sample(3,'周末飞盘开放场','体育运动','小屿','西操场','16'),
    sample(4,'胶片与光影 · 校园漫步','社团活动','拾光摄影社','图书馆南门','15'),
    sample(5,'校园晨跑','体育运动','云朵','田径场','06'),
]
catalog[3].update(link='https://school.invalid/lecture')
catalog[3]['sessions'][0]['instructions'] = '无需报名'
catalog.append(dict(catalog[3],id='lecture',source='school',nickname='演示官网'))
catalog[2]['sessions'][0]['signup'] = 'https://registration.invalid/form'
mine = []
photos = {}
writes = []
reads = []
marks = []
errors = []
deny = False
verified = True
account = 'calendar-only'

def reply(route):
    req = route.request
    url = urlsplit(req.url)
    if url.netloc != 'calendar.invalid':
        errors.append('unexpected external request')
        return route.abort()
    path = url.path
    if path == '/':
        return route.fulfill(path=root/'index.html')
    if path.startswith('/assets/') and (root/'assets'/Path(path).name).is_file():
        return route.fulfill(path=root/'assets'/Path(path).name)
    path = path.removeprefix('/student/api/v1')
    query = parse_qs(url.query)
    if req.method == 'GET':
        reads.append((path,query))
    if path.startswith('/campus/events'):
        assert req.headers.get('x-web-session') == 'calendar-test'
        if deny:
            return route.fulfill(status=403,json={})
        if path == '/campus/events/marks':
            return route.fulfill(json=dict(items=marks))
        if '/photos/' in path:
            return route.fulfill(body=photos[path.split('/')[-1]],content_type='image/jpeg')
        if req.method == 'POST':
            data = req.post_data_json
            writes.append(data)
            op = data['op']
            if op == 'mark':
                assert set(data)=={'op','id','session','followed','registered'}
                marks[:] = [dict(id=data['id'],session=data['session'],followed=data['followed'],registered=data['registered'])]
            if op == 'submit':
                old = mine[0] if 'id' in data else {}
                if old:
                    assert data['version'] == old['version']
                assert not {'verified','creditVerified','source','owned','state'}.intersection(data)
                item = {**old,**data}
                for k in ('avatar','poster','qr'):
                    if data.get(k):
                        photos[k] = b64decode(data[k],validate=True)
                        item[k] = k
                org = bool(item['orgId'])
                item.update(id='posted',version=old.get('version',0)+1,state='published' if org else 'pending',
                            owned=True,verified=org,source='org' if org else 'student',creditVerified=False,note='')
                mine[:] = [item]
                return route.fulfill(json=dict(id='posted',version=item['version'],state=item['state']))
            if op == 'cancel':
                mine[0]['state'] = 'cancelled'
            return route.fulfill(json={})
        values = mine if 'mine' in query else catalog
        if 'id' in query:
            values = [v for v in values if v['id']==query['id'][0]]
        version = 'v'+str(len(writes))
        if query.get('version') == [version]:
            return route.fulfill(json=dict(unchanged=True,version=version))
        return route.fulfill(json=dict(items=values,more=False,version=version,me=me))
    values = {'/health':dict(ok=True,isolated=True),'/me':dict(username='测试同学',account=account),
              '/school/profile/verification':dict(bound=verified), '/school/schedule/snapshot':dict(weeks=[],version='0'),
              '/school/exams':[dict(key='A',scope='测试',data={'课程名称':'合成考试','考试具体时间':day(1)+' 19:00',
                                                        'start':'19:00','end':'20:00'})],
              '/school/scores':[], '/school/innovation':[], '/campus/articles':dict(items=[])}
    if path in values:
        return route.fulfill(json=values[path])
    route.fulfill(status=404,json={})

with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.environ.get('WEB_BROWSER'))
    page = browser.new_page(viewport=dict(width=1440,height=960))
    page.on('pageerror',lambda e: errors.append(str(e)))
    page.set_default_timeout(12000)
    page.route('**/*',reply)
    def click(name):
        page.get_by_role('button',name=name,exact=True).click()
    def shot(name):
        page.locator('.toast').wait_for(state='hidden')
        page.wait_for_timeout(400)
        page.screenshot(path=shots/('calendar-'+name+'.png'),animations='disabled')
        assert page.locator('.ac-page').evaluate('el => el.scrollWidth <= el.clientWidth + 1')
        for dialog in page.locator('.ac-dialog').all():
            assert dialog.evaluate('el => el.scrollWidth <= el.clientWidth + 1')
    def label(name):
        if name in ['目标类型','认定类型','以谁的名义发布']:
            return page.get_by_role('combobox',name=name,exact=True)
        return page.get_by_label(name,exact=True)
    def card(title):
        return page.locator('.ac-card').filter(has_text=title).first
    try:
        page.goto('https://calendar.invalid/')
        click('访客预览活动日历')
        card('海上观星夜').click()
        expect(page.locator('dialog')).to_contain_text('虚构')
        assert not any(p.startswith('/campus/events') for p,_ in reads)
        click('关闭')
        shot('guest')
        click('返回登录')
        page.add_init_script("sessionStorage.setItem('wxd:session','calendar-test')")
        page.goto('https://calendar.invalid/#活动日历//')
        page.reload()
        expect(card('海上观星夜')).to_be_visible()
        shot('recommend')
        expect(page.locator('.ac-card').filter(has_text='周末飞盘')).to_have_count(1)
        card('周末飞盘').click()
        click('查看同场官网讲座 · 投稿内容请比对原文')
        expect(page.locator('dialog')).to_contain_text('请核对官网原文')
        click('关闭')
        page.locator('.ac-more summary').click()
        label('筛选来源').select_option('school')
        expect(page.locator('.ac-card')).to_have_count(1)
        label('筛选来源').select_option('')
        label('报名方式').select_option('报名中')
        expect(page.locator('.ac-card')).to_have_count(1)
        label('报名方式').select_option('无需报名')
        expect(card('周末飞盘')).to_be_visible()
        label('报名方式').select_option('')
        label('快捷时间').select_option('明天')
        expect(page.locator('.ac-card')).to_have_count(1)
        label('快捷时间').select_option('')
        page.locator('.ac-more summary').click()
        click('刷新活动')
        expect(card('海上观星夜')).to_be_visible()
        assert any('version' in q for p,q in reads if p=='/campus/events')
        card('海上观星夜').click()
        click('关注场次')
        click('标记已报名')
        click('开启提醒')
        click('加入日程')
        click('确认加入')
        expect(page.locator('dialog')).to_contain_text('查看日程')
        page.locator('dialog button').filter(has_text='第 2 场').click()
        expect(page.locator('dialog')).to_contain_text('名额已满')
        expect(page.locator('dialog')).not_to_contain_text('取消报名标记')
        click('举报或纠错')
        label('反馈理由').fill('模拟纠错')
        click('提交反馈')
        expect(page.locator('dialog')).to_contain_text('反馈已提交')
        click('关闭')
        assert not any(p.endswith('marks') or p.endswith('innovation') for p,_ in reads)
        assert not any(w['op']=='mark' for w in writes)
        assert '海上观星夜' not in page.evaluate('JSON.stringify(localStorage)')
        click('我的')
        expect(page.locator('.ac-card')).to_have_count(1)
        click('已报名')
        expect(card('海上观星夜')).to_be_visible()
        click('推荐与同步')
        click('添加目标')
        click('添加目标')
        label('目标类型').last.select_option('innovation')
        label('还差多少').last.fill('1')
        for name in ['考试','创新记录','已报名活动','首页建议','同步关注与报名']:
            label(name).check()
        click('完成')
        click('推荐')
        expect(card('海上观星夜')).to_contain_text('与考试冲突')
        expect(page.locator('.ac-featured')).to_contain_text('纸上造船')
        assert any(p.endswith('marks') for p,_ in reads)
        card('纸上造船').click()
        click('关注场次')
        expect(page.locator('dialog')).to_contain_text('取消关注')
        click('关闭')
        assert writes[-1]['op']=='mark'
        click('月历')
        shot('month')
        click('周历')
        page.set_viewport_size(dict(width=390,height=844))
        page.emulate_media(color_scheme='dark')
        shot('week-dark')
        click('推荐')
        shot('mobile-dark')
        card('纸上造船').click()
        shot('detail-dark')
        click('关闭')
        click('发布活动')
        shot('editor-mobile')
        page.set_viewport_size(dict(width=1440,height=960))
        page.emulate_media(color_scheme='light')
        label('公开昵称').fill('星河')
        label('活动标题').fill('合成发布体验')
        page.evaluate("window.dispatchEvent(new Event('refresh-web'))")
        expect(label('活动标题')).to_have_value('合成发布体验')
        label('活动介绍').fill('合成测试活动')
        label('主办方').fill('海风社')
        label('地点').fill('云帆厅')
        label('报名说明').fill('无需报名')
        for k,v in [('可见范围','海洋学院'), ('参加范围','2026级')]:
            block = page.locator('.ac-scope').filter(has_text=k)
            block.locator('summary').click()
            block.get_by_label(v).check()
            block.locator('summary').click()
        image = page.evaluate("()=>{const c=document.createElement('canvas');return c.toDataURL('image/png').split(',')[1]}")
        for k in ['头像','海报','报名二维码']:
            label(k).set_input_files(dict(name='test.png',mimeType='image/png',buffer=b64decode(image)))
            expect(page.locator('dialog img[alt="'+k+'"]')).to_be_visible()
        click('添加场次')
        click('添加认定条件')
        label('认定类型').select_option('volunteer')
        label('认定条件').fill('完成签到')
        page.locator('dialog').evaluate('el=>el.scrollTop=0')
        shot('editor')
        click('提交审核')
        expect(card('合成发布体验')).to_contain_text('待审核')
        assert writes[-1]['visible']['colleges'] == ['海洋学院']
        assert writes[-1]['eligible']['grades'] == ['2026级']
        assert writes[-1]['benefits'][0]['scope'] == writes[-1]['eligible']
        card('合成发布体验').click()
        expect(page.locator('dialog img[alt="活动海报"]')).to_be_visible()
        click('编辑活动')
        label('活动标题').fill('合成编辑体验')
        click('删除海报')
        click('提交审核')
        expect(card('合成编辑体验')).to_be_visible()
        assert writes[-1]['poster']=='' and 'avatar' not in writes[-1] and 'qr' not in writes[-1]
        assert writes[-1]['sessions']==writes[-2]['sessions']
        card('合成编辑体验').click()
        click('取消活动')
        click('确认取消活动')
        expect(card('合成编辑体验')).to_contain_text('已取消')
        click('发布活动')
        label('以谁的名义发布').select_option('team')
        label('活动标题').fill('合成组织直发')
        click('确认发布')
        expect(card('合成组织直发')).to_contain_text('认证组织')
        assert writes[-1]['nickname']=='蓝湾志愿队'
        click('推荐')
        card('校园晨跑').click()
        click('标记已参加')
        click('关闭')
        click('我的')
        click('已参加')
        expect(card('校园晨跑')).to_be_visible()
        click('首页')
        expect(page.locator('.advice-preview')).to_have_count(1)
        page.locator('.advice-preview').click()
        expect(page.locator('dialog')).to_contain_text('活动详情')
        click('关闭')
        deny=True
        click('刷新活动')
        expect(page.locator('.ac-card')).to_have_count(0)
        expect(page.locator('main')).to_contain_text('重新核验')
        deny=False
        click('重新核验')
        expect(card('海上观星夜')).to_be_visible()
        # Let the first account finish its separate marks and watched-session checks.
        page.wait_for_load_state('networkidle')
        verified=False
        account='different-account'
        reads.clear()
        page.reload()
        expect(page.locator('main')).to_contain_text('核验本校教务身份')
        expect(page.locator('.ac-card')).to_have_count(0)
        assert not any(p.startswith('/campus/events') for p,_ in reads),reads
        verified=True
        page.reload()
        expect(card('海上观星夜')).to_be_visible()
        click('我的')
        expect(page.locator('.ac-empty')).to_contain_text('暂无符合条件')
        assert not any(p.endswith('marks') or p.endswith('innovation') for p,_ in reads)
        assert not errors,errors
        print('Calendar offline student flow passed')
    except Exception:
        print('Page errors',errors)
        page.screenshot(path=shots/'calendar-failure.png')
        raise
    finally:
        browser.close()
