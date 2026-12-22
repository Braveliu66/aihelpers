"""Manually inspect public, signed-out list pages in Edge. Never schedules a job."""
import argparse
from http.client import HTTPConnection
import json
from pathlib import Path

from playwright.sync_api import sync_playwright

PAGES = {
    "notices": "https://today.hitwh.edu.cn/1024/list.htm",
    "lectures": "https://today.hitwh.edu.cn/xsjz/list.htm",
}


def main():
    parser = argparse.ArgumentParser(description="本机管理员单次预览今日工大公开列表")
    parser.add_argument("channel", choices=[*PAGES, "both"])
    selected = parser.parse_args().channel
    token = (Path(__file__).resolve().parents[1] / ".local/admin.token").read_text().strip()
    headers = {"Authorization": "Bearer " + token, "Content-Type": "text/plain;charset=UTF-8"}
    # Keep the local admin key entirely separate from the browser and school requests.
    local = HTTPConnection("127.0.0.1", 8080, timeout=5)
    local.request("GET", "/admin", headers=headers)
    check = local.getresponse()
    check.read()
    if check.status != 200:
        raise SystemExit("无法验证本机管理服务，请检查 Docker 和本地管理密钥。")
    with sync_playwright() as p:
        browser = p.chromium.launch(channel="msedge", headless=True)
        for name, url in PAGES.items():
            if selected not in ("both", name):
                continue
            page = browser.new_page(java_script_enabled=False, service_workers="block")
            page.route("**/*", lambda route: route.continue_()
                       if route.request.resource_type == "document" and route.request.url == url
                       and route.request.redirected_from is None else route.abort())
            try:
                response = page.goto(url, wait_until="domcontentloaded", timeout=15000)
                if not response or response.status != 200 or response.url != url:
                    raise ValueError("列表不可用")
                listing = page.locator(".list_list_wrap")
                if listing.count() != 1:
                    raise ValueError("列表结构发生变化")
                html = ('<div class="list_list_wrap">' + listing.inner_html() + '</div>').encode("utf-8")
                local.request("POST", "/admin/preview/" + name, body=html, headers=headers)
                result = local.getresponse()
                body = result.read()
                if result.status != 200:
                    raise ValueError("无法解析列表")
                print(name, json.loads(body)["count"], "条，仅供管理页临时预览")
            except Exception as error:
                print(name, "预览失败，未替换之前的结果", type(error).__name__)
            finally:
                page.close()
        browser.close()
    local.close()
    print("http://127.0.0.1:8080/#admin")


if __name__ == "__main__":
    main()
