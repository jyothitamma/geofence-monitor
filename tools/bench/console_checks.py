#!/usr/bin/env python3
"""Accessibility scan (axe-core, WCAG 2.1 A/AA rules) of the console screens, keyboard-only alert
workflow, and recovery after a 30-second network loss.
Usage: python3 tools/bench/console_checks.py <users.json> <path to axe.min.js>
"""
import json, subprocess, sys, time, urllib.request
from playwright.sync_api import sync_playwright

users = {u["username"]: u["password"] for u in json.load(open(sys.argv[1]))}
AXE = open(sys.argv[2]).read()
TAGS = ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"]

def scan(page, name):
    page.add_script_tag(content=AXE)
    r = page.evaluate("t => axe.run(document, { runOnly: { type: 'tag', values: t } })", TAGS)
    bad = [(v["id"], v["impact"], len(v["nodes"])) for v in r["violations"]]
    print(f"axe {name}: {len(r['passes'])} rules passed, {len(bad)} violations {bad}")
    return r["violations"]

with sync_playwright() as p:
    b = p.chromium.launch()
    # bypass_csp: only so the test can inject axe; the real console keeps its strict policy
    ctx = b.new_context(viewport={"width": 1400, "height": 900}, bypass_csp=True)
    page = ctx.new_page()
    page.goto("http://localhost:8080/")
    page.wait_for_selector("#username")
    scan(page, "sign-in screen")

    # keyboard only: Tab to the fields, type, Enter
    page.keyboard.press("Tab") if page.evaluate("document.activeElement.id") != "username" else None
    page.keyboard.type("op03"); page.keyboard.press("Tab"); page.keyboard.type(users["op03"]); page.keyboard.press("Enter")
    page.wait_for_selector("text=Live", timeout=30000)
    page.wait_for_timeout(2000)
    v = scan(page, "console with alerts")

    # keyboard-only claim: Tab until a Claim button has focus, press Enter
    for _ in range(200):
        page.keyboard.press("Tab")
        if page.evaluate("document.activeElement && document.activeElement.textContent === 'Claim'"):
            outline = page.evaluate("getComputedStyle(document.activeElement).outlineStyle")
            page.keyboard.press("Enter")
            break
    page.wait_for_selector(".outcome.ok:not(:empty)", timeout=10000)
    print("keyboard-only claim:", page.locator(".outcome").inner_text(), "| focus outline:", outline)
    # resolve form open, scanned too
    page.click("button:has-text('Mine')")
    page.click(".alert button:has-text('Resolve')")
    scan(page, "resolve form open")

    # 30-second network loss, simulated by freezing the load balancer: packets are no longer answered,
    # so the open stream goes silent exactly as on a dropped network (no error, no close).
    token = json.load(urllib.request.urlopen(urllib.request.Request("http://localhost:8080/api/v1/auth/login",
        data=json.dumps({"username": "op04", "password": users["op04"]}).encode(), headers={"Content-Type": "application/json"})))["accessToken"]
    page.click("button:has-text('Open')")
    open_id = page.locator(".alert.open .alert-meta span").first.inner_text().lstrip("#")
    compose = ["docker", "compose", "-f", "deploy/compose.yaml"]
    subprocess.run(compose + ["pause", "lb"], check=True, capture_output=True)
    t0 = time.time()
    page.wait_for_selector(".badge.down", timeout=60000)
    detected = time.time() - t0
    # while the console is cut off, another operator claims that alert (straight to a backend)
    subprocess.run(compose + ["exec", "-T", "backend-1", "curl", "-s", "-X", "POST", "-H", "Authorization: Bearer " + token,
                              f"http://localhost:8080/api/v1/alerts/{open_id}/claim"], check=True, capture_output=True)
    time.sleep(max(0, 30 - (time.time() - t0)))
    subprocess.run(compose + ["unpause", "lb"], check=True, capture_output=True)
    t1 = time.time()
    page.wait_for_selector(".badge.live", timeout=60000)
    recovered = time.time() - t1
    page.click("button:has-text('Claimed')")
    page.wait_for_timeout(1000)
    seen = page.locator(f".alert:has-text('#{open_id}')").inner_text() if page.locator(f".alert:has-text('#{open_id}')").count() else "(not found)"
    print(f"30 s network loss: interrupted banner after {detected:.0f}s; back to Live {recovered:.0f}s after the network returned, no reload")
    print(f"alert #{open_id} claimed by op04 during the outage now shows: {' '.join(seen.split()[:12])}")
    page.screenshot(path="docs/evidence/console-after-outage.png")
    b.close()
