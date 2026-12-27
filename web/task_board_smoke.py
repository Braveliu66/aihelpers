from playwright.sync_api import sync_playwright, expect
from pathlib import Path
from hashlib import sha256
import sys

# 使用离线演示包与独立浏览器上下文，不读取当前用户资料。
entry = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent / 'dist/index.html'
with sync_playwright() as p:
    b = p.chromium.launch(channel='msedge')
    page = b.new_page(viewport={'width': 1380, 'height': 920})
    page.set_default_timeout(6500)
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('dialog', lambda d: d.accept('实验报告') if d.type == 'prompt' else d.accept())
    page.goto(entry.resolve().as_uri() + '#学习规划/待办清单/')

    def btn(s):
        return page.get_by_role('button', name=s, exact=True).first

    def originals():
        return page.evaluate("""async () => {
            const get = req => new Promise((ok, fail) => {
                req.onsuccess = () => ok(req.result)
                req.onerror = () => fail(req.error)
            })
            const db = await get(indexedDB.open('wxd:v1:1:task-board'))
            const keys = await get(db.transaction('data').objectStore('data').getAllKeys())
            db.close()
            return keys.filter(k => /^[0-9a-f]{64}$/.test(k))
        }""")

    expect(page.locator('.td-shell')).to_be_visible()
    btn('新建文件夹').click()
    expect(page.locator('.td-detail')).to_be_visible()
    btn('关闭详情').click()
    page.locator('.td-add textarea').fill('收集实验资料\n写实验报告\n提交实验报告')
    btn('拆分并串联').click()
    expect(page.locator('.td-row')).to_have_count(3)
    expect(page.locator('.td-row').first).to_contain_text("收集实验资料")

    btn('关系图').click()
    expect(page.locator('.td-map button')).to_have_count(3)
    btn('连线').click()
    page.locator('.td-map button').filter(has_text='提交实验报告').click()
    page.locator('.td-map button').filter(has_text='收集实验资料').first.click()
    expect(page.locator('.toast')).to_contain_text('循环')
    btn('结束连线').click()
    page.locator('.td-map button').filter(has_text='收集实验资料').first.click()
    expect(page.locator('.td-detail')).to_be_visible()
    picker = page.locator('.td-detail input[type=file]')
    picker.set_input_files({'name': '放弃.txt', 'mimeType': 'text/plain', 'buffer': b'discard'})
    expect(btn('放弃.txt')).to_be_visible()
    btn('关闭详情').click()
    expect(page.locator('.td-detail')).to_be_hidden()
    assert originals() == [], '放弃草稿后不应保存原件'
    page.locator('.td-map button').first.click()
    expect(page.locator('.td-detail')).to_be_visible()
    page.locator('.td-detail textarea').fill('**参考资料**\n- [ ] 论文')
    btn('预览').click()
    page.locator('.td-check input').click()
    picker.set_input_files([{'name': '移除.txt', 'mimeType': 'text/plain', 'buffer': b'remove'},
                            {'name': '示例.txt', 'mimeType': 'text/plain', 'buffer': b'example'}])
    expect(page.locator('.td-detail')).to_contain_text('示例.txt')
    btn('移除附件移除.txt').click()
    assert originals() == [], '保存前不应写入原件'
    with page.expect_download() as preview:
        btn('示例.txt').click()
    assert preview.value.path().read_bytes() == b'example'
    btn('保存').click()
    expect(page.locator('.td-detail')).to_be_hidden()
    assert originals() == [sha256(b'example').hexdigest()]
    page.locator('.td-map button').first.click()
    with page.expect_download() as saved:
        btn('示例.txt').click()
    assert saved.value.path().read_bytes() == b'example'
    btn('关闭详情').click()
    page.locator('.td-nav>button').first.click()
    expect(page.locator('.td-content')).to_contain_text('收集实验资料')
    expect(page.locator('.td-content')).not_to_contain_text('写实验报告')
    btn('完成收集实验资料').click()
    expect(page.locator('.td-content')).to_contain_text('写实验报告')
    page.reload()
    expect(page.locator('.td-content')).to_contain_text('写实验报告')

    page.set_viewport_size({'width': 480, 'height': 850})
    btn('打开菜单').click()
    btn('已完成').click()
    btn('撤销完成收集实验资料').click()
    expect(page.locator('.td-content')).not_to_contain_text('收集实验资料')
    btn('打开菜单').click()
    page.locator('.td-nav>button').first.click()
    expect(page.locator('.td-content')).to_contain_text('收集实验资料')
    page.set_viewport_size({'width': 1380, 'height': 920})
    btn('多选').click()
    page.locator('.td-batch input[type=checkbox]').check()
    btn('暂停').click()
    expect(page.locator('.td-content')).not_to_contain_text('收集实验资料')
    btn('等待中').click()
    expect(page.locator('.td-content')).to_contain_text('收集实验资料')
    page.locator('.td-name').filter(has_text='收集实验资料').first.click()
    btn('恢复').click()
    page.locator('.td-nav>button').first.click()
    expect(page.locator('.td-content')).to_contain_text('收集实验资料')

    page.locator('.planner .tabs').get_by_text('日历', exact=True).click()
    page.locator(".pl-queue").first.drag_to(page.locator('.pl-cell.pl-today[data-hour="13"]'))
    expect(page.locator('.pl-cell.pl-today[data-hour="13"]')).to_contain_text('提交实验报告')
    btn('时间轴').click()
    expect(page.locator('.pl-timeline')).to_contain_text('提交实验报告')
    assert not errors, errors
    print('PASS: task chain, cycle, checklist, attachment, narrow layout, undo, bulk, timeline')
    # Separate pre-upgrade browser. Verify both task stores survive migration and a reload.
    legacy = b.new_page()
    legacy.goto(entry.resolve().as_uri() + '#学习规划/待办清单/')
    expect(legacy.locator('.td-shell')).to_be_visible()
    legacy.evaluate("""() => {
        const old = {id: 'legacy-a', title: '原有作业', date: '2026-01-02', done: false,
                     deadline: '2026-01-02T10:30', source: 'legacy-course'}
        localStorage.setItem('wxd:v1:2:tasks', JSON.stringify([old,
            {...old, id:'legacy-b', done:true, title:'旧打卡'}]))
        localStorage.setItem('wxd:v1:2:planner-trash', JSON.stringify([
            {...old, id:'legacy-c', title:'旧回收项'}]))
        localStorage.setItem('wxd:demo', '2')
    }""")
    legacy.reload()
    expect(legacy.locator('.td-content')).to_contain_text('原有作业')
    assert legacy.evaluate("['tasks','planner-trash'].every(k=>!localStorage.getItem('wxd:v1:2:'+k))")
    legacy.reload()
    expect(legacy.locator('.td-content')).to_contain_text('原有作业')
    for tab, title in [('已完成', '旧打卡'), ('回收站', '旧回收项')]:
        legacy.locator('.td-nav').get_by_text(tab, exact=True).first.click()
        expect(legacy.locator('.td-content')).to_contain_text(title)
    print('PASS: legacy migration, account isolation, completion, trash and reload')
    b.close()
