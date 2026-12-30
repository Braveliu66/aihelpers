"""Exercise built UI, Web gateway, Rust student TLS route and a disposable PostgreSQL instance."""
import os
from pathlib import Path
import re
import secrets
from time import perf_counter
import subprocess
from urllib.parse import urlsplit
from playwright.sync_api import expect, sync_playwright

assert os.environ['STUDENT_TEST']=='1' and os.environ['STUDENT_PORT'] in ('18778', '30778')
db=os.environ['TEST_DB_CONTAINER']
assert re.fullmatch('[a-f0-9]{64}',db)
base='http://127.0.0.1:'+os.environ['STUDENT_PORT']
def sql(statement):
    result=subprocess.run(['docker','exec','-i',db,'psql','-qAtX','-v','ON_ERROR_STOP=1','-U','postgres','-d','aihelper_test'],input=statement.encode(),capture_output=True)
    if result.returncode:
        raise AssertionError(result.stderr.decode()[:450])
    return result.stdout.decode().strip()

def mock_school_ui(browser):
    # Script only the school interaction. No school credentials or requests leave the browser.
    page=browser.new_page()
    page.set_default_timeout(6000)
    stages=iter([{'state':'password'},{'state':'login','step':'submitted'},{'state':'choose'},{'state':'selected'},
                 {'state':'code'},{'state':'portal','identityVerified':True}])
    actions=[]
    def intercept(route):
        req=route.request
        path=urlsplit(req.url).path.removeprefix('/student/api/v1')
        if path=='/health':
            route.fulfill(json={'ok':True,'isolated':True})
        elif path=='/school/login' and req.method=='POST':
            actions.append('start')
            route.fulfill(json={'key':'fixture-ticket'})
        elif path=='/school/login/verify':
            actions.append(req.post_data_json['action'])
            route.fulfill(json={})
        elif path=='/school/login':
            route.fulfill(json=next(stages))
        elif path=='/auth/school-session':
            actions.append('exchange')
            route.fulfill(json={'key':'fixture-session'})
        elif path=='/me':
            route.fulfill(json={'account':'scripted','username':'同学'})
        else:
            route.fulfill(status=403,json={})
    page.route('**/student/api/v1/**',intercept)
    page.goto(base)
    expect(page.locator('.connection')).to_contain_text('隔离测试')
    page.locator('[name=username]').fill('0000')
    expect(page.locator('.continue')).to_be_disabled()
    page.get_by_role('checkbox').check()
    page.locator('.continue').click()
    page.locator('[name=password]').fill('test')
    page.locator('.continue').click()
    expect(page.locator('.auth-step')).to_contain_text('正在等待校方验证结果')
    page.get_by_text('短信验证',exact=True).click()
    page.get_by_text('发送验证码',exact=True).click()
    page.locator('[name=code]').fill('123456')
    page.locator('.continue').click()
    expect(page.locator('.welcome')).to_be_visible()
    assert actions==['start','password','sms','send','submit','exchange'],actions
    assert page.evaluate("sessionStorage.getItem('school-ticket')") is None
    page.context.close()
    for reason, hint in [('login_controls_timeout','登录表单暂不可用'),
                         ('login_target_unavailable','登录按钮不可用'),
                         ('login_unconfirmed','校方尚未确认登录'),
                         ('school_tls_error','证书校验失败'),
                         ('school_https_warning','未能建立 HTTPS 连接'),
                         ('jwts_login_link_missing','统一认证入口')]:
        stages=iter([{'state':'schedule_failed' if reason.startswith(('school_', 'jwts_')) else 'failed','reason':reason}])
        page=browser.new_page()
        page.route('**/student/api/v1/**',intercept)
        page.goto(base)
        page.locator('[name=username]').fill('0000')
        page.get_by_role('checkbox').check()
        page.locator('.continue').click()
        expect(page.get_by_role('alert')).to_contain_text(hint)
        expect(page.locator('[name=password]')).to_have_count(0)
        page.context.close()
    assert actions.count('password')==1
    from datetime import date,timedelta
    for final in ['schedule_failed','ready']:
        stages=iter([{'state':'portal'}, {'state':'portal','identityVerified':True}])
        page=browser.new_page(viewport={'width':1440,'height':940})
        page.set_default_timeout(8000)
        reads=[]
        def background(route):
            path=urlsplit(route.request.url).path.removeprefix('/student/api/v1')
            if path=='/me':
                route.fulfill(json={'account':'scripted','username':'同学','schoolLogin':True,'schoolRefresh':True,'isolated':True})
            elif path=='/school/profile/verification':
                route.fulfill(json={'bound':True})
            elif path=='/school/login-progress':
                reads.append('progress')
                if reads.count('progress')==1:
                    route.fulfill(json={'state':'portal'})
                else:
                    route.fulfill(json={'state':final,'reason':'jwts_browser_error' if final=='schedule_failed' else None})
            elif path=='/school/schedule/snapshot':
                reads.append('snapshot')
                now=date.fromisoformat(page.evaluate("new Date().toLocaleDateString('sv-SE',{timeZone:'Asia/Shanghai'})"))
                term=str(now.year)+'秋'
                title='更新后课程' if reads.count('snapshot')>1 else '服务器已存课程'
                data=dict(term=term,week='第1周',dates=[(now+timedelta(days=i-now.weekday())).strftime('%m/%d') for i in range(7)],entries=[dict(name=title,day=now.isoweekday(),period='1-2',sessions=[dict(place='教室')])])
                route.fulfill(json={'version':'v1','weeks':[dict(key='第1周',scope=term,checkedAt=now.isoformat(),data=data)]})
            elif path=='/school/exams':route.fulfill(json=[])
            elif path.startswith('/campus/articles') or path.startswith('/experiences'):route.fulfill(json={'items':[]})
            elif path=='/ai-daily/latest':route.fulfill(json={'state':'pending'})
            else:intercept(route)
        page.route('**/student/api/v1/**',background)
        page.goto(base)
        page.locator('[name=username]').fill('0000')
        page.get_by_role('checkbox').check()
        page.locator('.continue').click()
        expect(page.locator('.welcome')).to_contain_text('门户登录成功')
        assert not reads
        expect(page.locator('.rail')).to_contain_text('服务器已存课程')
        expect(page.locator('.rail')).to_contain_text('后台更新')
        if final=='schedule_failed':
            expect(page.locator('.rail')).to_contain_text('新教务页面加载失败')
            expect(page.locator('.rail')).to_contain_text('服务器已存课程')
            assert reads.count('snapshot')==1,reads
        else:
            expect(page.locator('.rail')).to_contain_text('更新后课程')
            assert reads.count('snapshot')==2,reads
        assert reads.count('progress')==2,reads
        page.context.close()
    print('PASS: portal home, server snapshot during refresh, failure retention and successful replacement')
    print('PASS: school consent, password and SMS UI only (scripted responses)')

def run(browser):
    ctx=browser.new_context(viewport={'width':1440,'height':960})
    page=ctx.new_page()
    page.set_default_timeout(5000)
    requests,errors,states=[],[],[]
    page.on('request',lambda req:requests.append(urlsplit(req.url)))
    page.on('response',lambda r:states.append((urlsplit(r.url).path,r.status)))
    page.on('pageerror',lambda err:errors.append(str(err)[:120]))
    Path('shots').mkdir(exist_ok=True)
    def shot(s):
        page.wait_for_timeout(170)
        page.screenshot(path='shots/live-'+s+'.png')
    def click(label):
        page.get_by_role('button',name=label,exact=True).first.click()
    def go(label):
        page.locator('.left').get_by_role('button',name=label,exact=True).click()
    def auth(username,register=False,password=''):
        click('注册' if register else '账号登录')
        page.locator('[name=username]').fill(username)
        page.locator('[name=password]').fill(password or pwd)
        click('注册并登录' if register else '登录')
    def logout():
        go('个人设置')
        click('退出登录')
        expect(page.locator('.login-fields')).to_be_visible()
    pwd=secrets.token_hex(12)
    assert sql('select current_database()')=='aihelper_test'
    try:
        assert ctx.request.get(base+'/student/api/v1/me').status==403
        assert ctx.request.get(base+'/student/api/v1/me',headers={'X-Student-Web':'1'}).status==401
        assert ctx.request.get(base+'/api/v1/me',headers={'X-Student-Web':'1'}).status==404
        page.goto(base)
        expect(page.locator('.connection')).to_contain_text('已连接')
        expect(page.locator('.continue')).to_be_disabled()
        shot('login')
        initial=page.evaluate("performance.getEntriesByType('resource').filter(e=>e.name.includes('/assets/')).reduce((sum,e)=>sum+e.encodedBodySize,0)")
        assert 0<initial<400000, initial
        print('Initial assets (compressed bytes)',initial,flush=True)
        auth('测试同学',True)
        expect(page.locator('.identity')).to_be_visible()
        expect(page.locator('.welcome')).to_contain_text('测试同学')
        assert not any('/campus/articles' in url.path for url in requests)
        logout()
        auth('测试同学',password='invalid-pass')
        expect(page.get_by_role('alert')).to_contain_text('不正确')
        sql(Path('test-fixtures.sql').read_text(encoding='utf-8-sig'))
        started=perf_counter()
        auth('测试同学')
        expect(page.locator('.agenda')).to_contain_text('高等数学')
        expect(page.locator('.feed-grid')).to_contain_text('关于期末考试安排的通知')
        expect(page.locator('.feed-grid')).to_contain_text('本地日报')
        print('Login to home content (ms)',round(1000*(perf_counter()-started)),flush=True)
        shot('home')
        assert not any('/libraryPdf-' in url.path or '/libraryPreview-' in url.path for url in requests)
        assert not any('/campus/articles/' in url.path for url in requests)
        page.keyboard.press('Control+k')
        page.locator('.finder input').fill('期末考试')
        page.locator('.find-results .link-line').first.click()
        expect(page.locator('.campReader')).to_contain_text('请提前十五分钟到达考场')
        click('加入待办')
        click('确认添加')
        shot('campus')
        go('学习规划')
        expect(page.locator('.pl-queue').first).to_contain_text('期末考试')
        page.locator('.pl-queue').first.drag_to(page.locator('.pl-cell.pl-today[data-hour="13"]'))
        expect(page.locator('.pl-cell.pl-today[data-hour="13"]')).to_contain_text('期末考试')
        go('教务')
        expect(page.locator('main')).to_contain_text('A201')
        shot('academic')
        go('活动日历')
        click('发布活动')
        dialog=page.locator('dialog.ac-dialog')
        day=sql("SELECT (now() AT TIME ZONE 'Asia/Shanghai')::date+1")
        for label,value in [('公开昵称','海岸同学'),('活动标题','海岸观察日'),('主办方','自然观察小组'),
                            ('活动介绍','共绘海岸植物地图'),('开始时间',day+'T15:00'),
                            ('结束时间',day+'T17:00'),('地点','北门集合'),('总名额','36'),('报名说明','现场参加')]:
            dialog.get_by_label(label,exact=True).fill(value)
        click('添加认定条件')
        dialog.get_by_label('数量',exact=True).fill('0.5')
        dialog.get_by_label('认定条件',exact=True).fill('提交观察记录后申请')
        with page.expect_response(lambda r:r.request.method=='POST' and
                                  urlsplit(r.url).path=='/student/api/v1/campus/events') as response:
            click('提交审核')
        assert response.value.status==200 and response.value.json()['state']=='pending'
        card=page.locator('.ac-card').filter(has_text='海岸观察日').first
        # 新账号尚无已审核昵称，不能公开表单中临时填写的名字。
        expect(card).to_contain_text('校园同学')
        expect(card).not_to_contain_text('海岸同学')
        expect(card).to_contain_text('待审核')
        assert sql("SELECT data#>>'{benefits,0,amount}' FROM campus.event_revision WHERE state='pending' AND data->>'title'='海岸观察日'")=='0.5'
        shot('events-submitted')
        go('教务')
        page.get_by_title('消息中心').click()
        page.locator('dialog .wi-list button').filter(has_text='学习空间开放提醒').click()
        expect(page.locator('dialog')).to_contain_text('晚上九点')
        page.keyboard.press('Escape')
        go('个人设置')
        click('缓存')
        clear_cache=page.get_by_role('button',name=re.compile('清除本页网络缓存'))
        expect(clear_cache).to_contain_text('500 MB')
        expect(clear_cache).not_to_contain_text('（0 B / 500 MB）')
        shot('cache')
        clear_cache.click()
        expect(clear_cache).to_contain_text('（0 B / 500 MB）')
        click('消息订阅')
        page.get_by_role('switch',name='订阅 AI 日报').click()
        expect(page.get_by_role('switch',name='订阅 AI 日报')).to_be_checked()
        page.reload()
        expect(page.get_by_role('switch',name='订阅 AI 日报')).to_be_checked()
        digest = base + '/student/api/v1/campus/articles?limit=5&channel=notice'
        with page.expect_response(lambda r:r.url == digest) as first:
            go('首页')
        tag = first.value.headers.get('etag')
        assert first.value.status == 200 and tag
        expect(page.locator('.feed-grid')).to_contain_text('关于期末考试安排的通知')
        go('校园')
        started=perf_counter()
        go('首页')
        expect(page.locator('.feed-grid')).to_contain_text('关于期末考试安排的通知')
        print('Return to home content (ms)',round(1000*(perf_counter()-started)),flush=True)
        expect(page.locator('.agenda')).to_contain_text('高等数学')
        assert any(url.path.endswith('/school/schedule/snapshot') and url.query.startswith('version=') for url in requests)
        # 首页短暂保留。回访显示速度和已展示栏目重新校验分别计量。
        def refresh_digest():
            with page.expect_response(lambda r:r.url == digest) as refreshed:
                page.evaluate("window.dispatchEvent(new Event('refresh-web'))")
            response = refreshed.value
            assert response.request.headers.get('if-none-match') == tag
            return response
        assert refresh_digest().status == 304
        expect(page.locator('.feed-grid')).to_contain_text('关于期末考试安排的通知')
        assert sql("""UPDATE campus.feed_article SET title='期末考试安排已更新', revision=revision+1
            WHERE current_database()='aihelper_test' AND school='hitwh' AND site='today'
            AND channel='notice' AND external_id='fixture-web-notice' RETURNING 1""") == '1'
        changed = refresh_digest()
        assert changed.status == 200 and changed.headers.get('etag') and changed.headers['etag'] != tag
        expect(page.locator('.feed-grid')).to_contain_text('期末考试安排已更新')
        expect(page.locator('.feed-grid')).not_to_contain_text('关于期末考试安排的通知')
        for label,path in [('闲置集市','market/items'),('好物与美食','shares'),('经验分享与求助','experiences'),('同频交友','friendship/status')]:
            with page.expect_response(lambda r: urlsplit(r.url).path=='/student/api/v1/'+path) as response:
                if label=='闲置集市':
                    go('校园生活')
                else:
                    click(label)
            assert response.value.status in (200,304), label
            tag = response.value.headers.get('etag')
            assert tag, label
        for label,path in [('闲置集市','market/items'),('好物与美食','shares'),('经验分享与求助','experiences'),('同频交友','friendship/status')]:
            started=perf_counter()
            with page.expect_response(lambda r: urlsplit(r.url).path=='/student/api/v1/'+path) as response:
                click(label)
            assert response.value.status==304, (label,response.value.status)
            if path=='friendship/status':
                assert int(response.value.headers['x-youpu-time'])>0
                expect(page.locator('.friends-stack')).to_contain_text('请先在手机端完善交友卡')
                assert not any(r.path.endswith('/friendship/conversations') for r in requests)
            print('Revalidated',path,round(1000*(perf_counter()-started)),'ms',flush=True)
        go('资料库')
        page.locator('main .tabs').get_by_text('笔记',exact=True).click()
        click('新建笔记')
        editor=page.get_by_label('笔记正文')
        expect(editor).to_be_editable()
        with page.expect_popup() as popup:
            page.get_by_title('在独立窗口打开笔记').click()
        child=popup.value
        child.get_by_text('接管编辑').click(timeout=4800)
        expect(editor).not_to_be_editable()
        child.get_by_label('笔记正文').fill('第二屏的笔记')
        expect(editor).to_have_value('第二屏的笔记')
        child.close()
        expect(editor).to_be_editable()
        go('首页')
        expect(page.locator('.feed-grid')).to_contain_text('期末考试')
        ctx.set_offline(True)
        expect(page.locator('.status')).to_contain_text('离线')
        expect(page.locator('.feed-grid')).not_to_contain_text('期末考试')
        page.get_by_title('添加待办').click()
        page.locator('.new-task input').first.fill('离线学习')
        click('确认添加')
        ctx.set_offline(False)
        expect(page.locator('.feed-grid')).to_contain_text('期末考试')
        # The local host can serve the Web app while the WAN is down.
        page.route('**/student/api/v1/me', lambda route: route.fulfill(status=502), times=1)
        page.reload()
        # An already verified local gateway session resumes home automatically.
        expect(page.locator('.agenda')).to_contain_text('离线学习')
        expect(page.locator('.status')).to_contain_text('仅存本机')
        expect(page.locator('.feed-grid')).not_to_contain_text('期末考试')
        go('个人设置')
        click('数据同步')
        click('重新核验')
        expect(page.locator('.status')).to_contain_text('隔离测试')
        go('首页')
        expect(page.locator('.feed-grid')).to_contain_text('期末考试')
        assert all(r.hostname=='127.0.0.1' and r.port==urlsplit(base).port for r in requests if r.scheme.startswith('http'))
        assert not any(r.path.endswith(('/refresh','/school/login')) for r in requests)
        go('资料库')
        page.locator('main .tabs').get_by_text('笔记',exact=True).click()
        expect(editor).to_have_value('第二屏的笔记')
        paper=ctx.new_page()
        paper.set_content('<h1>Calculus</h1><p>Chapter 6. Definite integrals</p><h1 style="break-before:page">Exercises</h1>')
        pdf=paper.pdf()
        paper.close()
        go('资料库')
        page.locator('.libPage input[type=file]').set_input_files({'name':'第六章.pdf','mimeType':'application/pdf','buffer':pdf})
        page.locator('.libRow .libLine').filter(has_text='第六章.pdf').click()
        text=page.locator('.libPdfText span').filter(has_text='Definite integrals').first
        text.evaluate('(el)=>{const r=document.createRange();r.selectNodeContents(el);getSelection().removeAllRanges();getSelection().addRange(r)}')
        click('摘录')
        expect(page.locator('.libRef').first).to_contain_text('第 1 页')
        page.get_by_title('下一页').click()
        expect(page.locator('.libPdfText')).to_contain_text('Exercises')
        page.locator('.libRef').first.click()
        expect(page.get_by_label('页码')).to_have_value('1')
        expect(text).to_be_visible()
        page.locator('.toast').wait_for(state='hidden')
        shot('reading')
        assert any('/libraryPdf-' in url.path for url in requests)
        with page.expect_popup() as popup:
            page.get_by_title('在独立窗口打开笔记').click()
        child=popup.value
        expect(child.locator('.libRef').first).to_contain_text('第 1 页')
        logout()
        expect(child.locator('.login-fields')).to_be_visible()
        child.close()
        auth('anotherstudent',True)
        expect(page.locator('.identity')).to_be_visible()
        expect(page.locator('body')).not_to_contain_text('离线学习')
        expect(page.locator('body')).not_to_contain_text('高等数学')
        sql("update app_session set expires_at=now() where account_id=(select id from app_account where username='anotherstudent')")
        page.reload()
        expect(page.locator('.login-fields')).to_be_visible()
        auth('测试同学')
        expect(page.locator('.agenda')).to_contain_text('离线学习')
        sql("update school_identity set active=false where student='fixture-webstudent'")
        go('校园')
        expect(page.locator('main')).to_contain_text('身份')
        expect(page.locator('main')).not_to_contain_text('期末考试')
        logout()
        assert not errors,errors
        print('PASS: verified student TLS, registration, identity, snapshot, search/detail, tasks, notices, daily, 304, life, PDF citation, dual-window notes, offline, logout, expiry and revocation')
    except Exception:
        print('Last responses by route:',states[-10:],'page errors:',errors)
        raise
    finally:
        ctx.close()
if __name__ == '__main__':
    with sync_playwright() as p:
        path = os.environ.get('WEB_BROWSER')
        with p.chromium.launch(executable_path=path, channel=None if path else 'msedge') as browser:
            run(browser)
            mock_school_ui(browser)
