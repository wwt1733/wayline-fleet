"""Run a disposable dashboard and check actual interaction, not static HTML."""

import os
import tempfile
from pathlib import Path
from playwright.sync_api import sync_playwright, expect
from stream import OPS, port, running


def check():
    web = port()
    with (
        tempfile.TemporaryDirectory() as tmp,
        running(Path(tmp), web, port()),
        sync_playwright() as p,
    ):
        browser = p.chromium.launch(
            channel=os.environ.get("BROWSER_CHANNEL"), headless=True
        )
        page = browser.new_page(
            viewport={"width": 1440, "height": 1060},
            locale="zh-CN",
            timezone_id="Asia/Shanghai",
        )
        errors = []
        page.on("pageerror", lambda err: errors.append(str(err)))
        page.goto(f"http://127.0.0.1:{web}")
        page.locator("#secret").fill(OPS)
        page.locator("#access button.primary").click()
        page.locator("#plot .empty").wait_for()
        page.locator("#demo").click()
        expect(page.locator("#demo")).to_be_enabled(timeout=15000)
        assert not page.locator("#error").is_visible(), page.locator("#error").inner_text()
        expect(page.locator(".car")).to_have_count(6)
        page.wait_for_timeout(1200)
        page.locator("#plot svg").wait_for()
        assert page.locator("#events tr").count() > 8
        assert not page.locator("#error").is_visible(), page.locator(
            "#error"
        ).inner_text()
        assert "WL-101" in page.locator("#carTitle").inner_text()
        if os.getenv("SAVE_PREVIEW") == "1":
            path = Path(__file__).resolve().parents[1] / "sample" / "preview.png"
            path.parent.mkdir(exist_ok=True)
            page.screenshot(path=str(path))
        page.locator("#play").click()
        page.wait_for_timeout(420)
        assert page.locator("#play").inner_text() == "暂停"
        page.locator("#play").click()
        page.locator("#eventFilter").select_option("alert")
        assert "偏离路线" in page.locator("#events").inner_text()
        page.locator("#search").fill("102")
        assert page.locator(".car").count() == 1
        page.locator(".car").click()
        expect(page.locator("#carTitle")).to_contain_text("102")
        page.set_viewport_size({"width": 390, "height": 850})
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
        assert not errors, errors
        browser.close()
        print(
            "PASS: desktop and mobile, sample ingestion, alerts, vehicle selection and playback"
        )


if __name__ == "__main__":
    check()
