"""Run with python test_library.py. Only synthetic records and intercepted requests."""
from hashlib import sha256
from pathlib import Path
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from time import monotonic
from unittest import TestCase, main
from uuid import uuid4
from playwright.sync_api import sync_playwright, expect

ROOT = Path(__file__).parent
FILE = "本地算法与复杂度".encode()


def mock_library(page, respond):
    def route_request(route):
        path = route.request.url.removeprefix("https://library.test")
        if path in ("/library/", "/library/library.js", "/library/library.css"):
            return route.fulfill(path=ROOT / ("index.html" if path == "/library/" else path.split("/")[-1]))
        if path.startswith("/api/v1/library/"):
            return respond(route, path.removeprefix("/api/v1/library/"))
        route.abort()
    page.route("**/*", route_request)
    page.goto("https://library.test/library/")
    page.wait_for_selector("#filters button")


class LibraryTest(TestCase):
    def test_search_1000(self):
        def respond(route, path):
            if path == "connect":
                return route.fulfill(json={"token": "sample", "owner": "test"})
            start = int(path.split("=")[1])
            end = min(start + 100, 1000)
            items = [dict(id=str(uuid4()), revision=i, hasFile=False, title=f"高等数学 · 练习 {i}",
                          note=f"导数和极限习题第{i}题" + ("重点归纳" if i % 100 == 42 else "练习册") +
                               "（只用于本机测试）" * 5, tags="数学", url="", fileName="", sha256="", size=0,
                          kind="note", favorite=False, deleted=False) for i in range(start + 1, end + 1)]
            route.fulfill(json=dict(items=items, more=end < 1000, next=end, usedBytes=0, limitBytes=268435456))

        with sync_playwright() as p:
            browser = p.chromium.launch(channel="msedge", headless=True)
            page = browser.new_page(service_workers="block")
            mock_library(page, respond)
            page.locator("#connection").click()
            page.locator("#code").fill("AA11223344BB")
            start = monotonic()
            page.locator("#pair").click()
            expect(page.locator("#count")).to_have_text("1000", timeout=25000)
            print(f"Initial sync 1,000 notes: {monotonic()-start:.3f}s")
            expect(page.locator(".row")).to_have_count(60)
            for query, count in [("重点归纳", 10), ("数学", 1000), ("43题", 10), ("导数 数学", 1000), ("归纳", 10)]:
                start = monotonic()
                page.locator("#query").fill(query)
                page.wait_for_function("document.querySelector('#count').textContent === '" + str(count) + "'")
                print(f"Search {query}: {1000*(monotonic()-start):.0f}ms")
            browser.close()

    def test_offline_shell(self):
        class Static(BaseHTTPRequestHandler):
            def do_GET(self):
                allowed = {"/library/": ("index.html", "text/html"),
                           "/library/library.js": ("library.js", "text/javascript"),
                           "/library/library.css": ("library.css", "text/css"),
                           "/library/sw.js": ("sw.js", "text/javascript")}
                if self.path not in allowed:
                    return self.send_error(404)
                name, mime = allowed[self.path]
                self.send_response(200)
                self.send_header("Content-Type", mime + "; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write((ROOT / name).read_bytes())

            def log_message(self, *_):
                pass

        with ThreadingHTTPServer(("127.0.0.1", 0), Static) as server, sync_playwright() as p, ExitStack() as cleanup:
            Thread(target=server.serve_forever, daemon=True).start()
            cleanup.callback(server.shutdown)
            browser = p.chromium.launch(channel="msedge", headless=True)
            page = browser.new_page()
            page.goto(f"http://127.0.0.1:{server.server_port}/library/")
            page.wait_for_function("!!navigator.serviceWorker.controller", timeout=4000)
            page.evaluate("fetch('/api/v1/library/changes?after=0')")
            page.context.set_offline(True)
            page.reload()
            expect(page.locator("#filters button")).to_have_count(6)
            cached = page.evaluate("""async () => (await (await caches.open((await caches.keys())[0])).keys())
                                   .map(req => new URL(req.url).pathname).sort()""")
            self.assertEqual(cached, ["/library/", "/library/library.css", "/library/library.js"])
            browser.close()

    def test_local_sync_and_conflict(self):
        requests, errors, cloud, files = [], [], {}, {}
        version = 0
        reject = False

        def respond(route, path):
            nonlocal version
            req = route.request
            requests.append(path)
            if path == "connect":
                return route.fulfill(json={"token": "sample", "owner": req.post_data_json["code"]})
            if reject or req.headers.get("authorization") != "Bearer sample":
                return route.fulfill(status=401)
            if path == "disconnect":
                return route.fulfill(status=204)
            if path.startswith("changes?after="):
                results = [x for x in cloud.values() if x["revision"] > int(path.split("=")[1])]
                return route.fulfill(json={"items": results, "more": False, "next": version,
                                           "usedBytes": 0, "limitBytes": 268435456})
            key = path.split("/")[1]
            if "/file" in path:
                if req.method == "GET":
                    return route.fulfill(body=files[key], content_type="application/octet-stream")
                files[key] = req.post_data_buffer
                self.assertEqual(req.headers["content-type"], "application/octet-stream")
                self.assertEqual(sha256(files[key]).hexdigest(), cloud[key]["sha256"])
                version += 1
                cloud[key].update(hasFile=True, revision=version, title="手机重命名")
            else:
                payload = req.post_data_json
                self.assertEqual(set(payload), set("base title kind url note tags favorite fileName size sha256 deleted".split()))
                if payload.pop("base") != cloud.get(key, {}).get("revision", 0):
                    return route.fulfill(status=409)
                version += 1
                cloud[key] = dict(payload, id=key, revision=version, hasFile=key in files)
            route.fulfill(json=cloud[key])

        with sync_playwright() as p:
            browser = p.chromium.launch(channel="msedge", headless=True)
            page = browser.new_page(service_workers="block")
            page.on("pageerror", lambda e: errors.append(str(e)))
            mock_library(page, respond)
            page.set_default_timeout(5000)
            page.locator("#addNote").click()
            page.locator("#title").fill("离散数学")
            page.locator("#note").fill("图论与生成树<script>alert(1)</script>")
            page.locator("#tags").fill("复习 复习,数学")
            page.locator("#save").click()
            expect(page.locator("#detail")).to_contain_text("图论")
            page.locator("#addLink").click()
            page.locator("#url").fill("https://example.org/learning")
            page.locator("#save").click()
            expect(page.locator("#detail a")).to_have_attribute("href", "https://example.org/learning")
            for _ in range(2):
                page.locator("#files").set_input_files(dict(name="lesson.md", mimeType="text/markdown", buffer=FILE))
                expect(page.locator("#detail")).to_contain_text("复杂度")
            page.reload()
            expect(page.locator(".row")).to_have_count(3)
            for word, target in [("生成树", "离散数学"), ("算法", "lesson.md"), ("复习 数学", "离散数学")]:
                page.locator("#query").fill(word)
                expect(page.locator(".row")).to_have_count(1)
                expect(page.locator(".row")).to_contain_text(target)
            page.locator("#remove").click()
            expect(page.locator(".row")).to_have_count(0)
            page.get_by_role("button", name="回收站", exact=True).click()
            expect(page.locator(".row")).to_have_count(1)
            page.locator("#remove").click()
            expect(page.locator(".row")).to_have_count(0)
            self.assertEqual(requests, [])
            page.locator("#query").clear()
            page.locator("#connection").click()
            page.locator("#code").fill("A1B2C3D4E5F6")
            page.locator("#includeLocal").check()
            page.locator("#pair").click()
            expect(page.locator("#connection")).to_contain_text("已同步")
            self.assertEqual(len(cloud), 3)
            self.assertEqual(files, {})
            version += 1
            long_url = "https://example.org/" + "中" * 300
            next(x for x in cloud.values() if x["kind"] == "link").update(url=long_url, revision=version)
            page.locator("#connection").click()
            page.locator("#uploadFiles").check()
            page.locator("#apply").click()
            expect(page.locator("#connection")).to_contain_text("已同步")
            self.assertEqual(list(files.values()), [FILE])
            expect(page.locator("#list")).to_contain_text("手机重命名")
            page.locator("#query").fill("中中中")
            expect(page.locator(".row")).to_have_count(1)
            expect(page.locator("#detail a")).to_have_text(long_url)
            page.locator("#query").clear()
            other = browser.new_page(service_workers="block")
            mock_library(other, respond)
            other.locator("#connection").click()
            other.locator("#code").fill("A1B2C3D4E5F6")
            other.locator("#pair").click()
            expect(other.locator("#connection")).to_contain_text("已同步")
            other.locator("#query").fill("lesson.md")
            expect(other.locator(".row")).to_have_count(1)
            expect(other.locator("#detail")).not_to_contain_text("复杂度")
            other.get_by_role("button", name="下载到本机").click()
            expect(other.locator("#detail")).to_contain_text("复杂度")
            other.locator("#connection").click()
            other.locator("#disconnect").click()
            expect(other.locator("#connection")).to_contain_text("仅本机")
            expect(other.locator(".row")).to_have_count(0)
            other.close()
            page.locator("#connection").click()
            page.locator("#pause").click()
            page.locator("#query").fill("生成树")
            expect(page.locator(".row")).to_have_count(1)
            page.locator("#edit").click()
            page.locator("#title").fill("我的离线改动")
            page.locator("#save").click()
            expect(page.locator("#detail")).to_contain_text("我的离线改动")
            version += 1
            remote = next(x for x in cloud.values() if x["kind"] == "note")
            remote.update(title="其他设备改动", revision=version)
            page.locator("#connection").click()
            page.locator("#pause").click()
            expect(page.locator("#detail")).to_contain_text("其他设备改动")
            expect(page.locator("#detail")).to_contain_text("我的离线改动")
            page.locator("#localWins").click()
            expect(page.locator("#connection")).to_contain_text("已同步")
            self.assertTrue(any(x["title"] == "我的离线改动" for x in cloud.values()))
            reject = True
            page.locator("#connection").click()
            page.locator("#syncNow").click()
            expect(page.locator("#connection")).to_contain_text("仅本机")
            expect(page.locator("body")).not_to_contain_text("我的离线改动")
            reject = False
            def pair_again():
                page.locator("#connection").click()
                page.locator("#code").fill("A1B2C3D4E5F6")
                page.locator("#pair").click()
                expect(page.locator("#connection")).to_contain_text("已同步")

            pair_again()
            page.locator("#connection").click()
            page.locator("#pause").click()
            page.locator("#addNote").click()
            page.locator("#note").fill("仅限同账号继续编辑")
            page.evaluate("""() => {
                const now = Date.now();
                Date.now = () => now + 13 * 3600000;
                window.dispatchEvent(new Event("online"));
            }""")
            expect(page.locator("#connection")).to_contain_text("仅本机")
            expect(page.locator("#editor")).not_to_be_visible()
            expect(page.locator("#note")).to_have_value("")
            pair_again()
            expect(page.locator("#note")).to_have_value("仅限同账号继续编辑")
            self.assertEqual(errors, [])
            browser.close()


if __name__ == "__main__":
    main()
