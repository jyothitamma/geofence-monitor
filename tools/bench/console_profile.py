#!/usr/bin/env python3
"""Console responsiveness at 5x replay speed (about 1,500 position updates per second).

Starts replay.py at --speed 5 against a fresh system, keeps the console open, pans and zooms the
map every few seconds, and records every main-thread task longer than 50 ms with the browser's
Long Tasks API (PerformanceObserver 'longtask'). Target from the brief: no task longer than 200 ms.
Usage: python3 tools/bench/console_profile.py <users.json> <replay dir>
"""
import json, subprocess, sys, time
from playwright.sync_api import sync_playwright

users = {u["username"]: u["password"] for u in json.load(open(sys.argv[1]))}
replay_dir = sys.argv[2]
OBSERVER = """
window.__long = [];
new PerformanceObserver(l => l.getEntries().forEach(e => window.__long.push(Math.round(e.duration))))
  .observe({ type: 'longtask', buffered: true });
"""
with sync_playwright() as p:
    browser = p.chromium.launch()
    page = browser.new_page(viewport={"width": 1500, "height": 900})
    page.goto("http://localhost:8080/")
    page.fill("#username", "op01"); page.fill("#password", users["op01"]); page.click("button[type=submit]")
    page.wait_for_selector("text=Live", timeout=30000)
    page.evaluate(OBSERVER)
    replay = subprocess.Popen(["python3", "replay.py", "--speed", "5", "--connections", "4"], cwd=replay_dir,
                              env={"FEED_PASSWORD": users["feed"], "PATH": "/usr/bin:/bin"},
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    start = time.time()
    box = page.locator(".map").bounding_box()
    cx, cy = box["x"] + box["width"] / 2, box["y"] + box["height"] / 2
    frames, step = [], 0
    while replay.poll() is None and time.time() - start < 170:
        page.mouse.move(cx, cy); page.mouse.down()
        page.mouse.move(cx + (80 if step % 2 else -80), cy + 40, steps=12); page.mouse.up()
        page.mouse.wheel(0, -300 if step % 4 < 2 else 300)
        fps = page.evaluate("""() => new Promise(r => { let n = 0; const t0 = performance.now();
            const f = () => { n++; if (performance.now() - t0 < 1000) requestAnimationFrame(f); else r(n); };
            requestAnimationFrame(f); })""")
        frames.append(fps)
        step += 1
        time.sleep(2)
    replay.wait(timeout=60)
    long_tasks = page.evaluate("window.__long")
    open_alerts = page.locator("button[aria-pressed=true]").inner_text()
    page.screenshot(path="docs/evidence/console-5x.png")
    browser.close()

print(f"duration: {time.time() - start:.0f}s at --speed 5, pan+zoom every ~3 s ({len(frames)} times)")
print(f"long tasks (>50 ms): {len(long_tasks)}; longest: {max(long_tasks) if long_tasks else 0} ms; "
      f"over 200 ms: {sum(1 for t in long_tasks if t > 200)}")
print(f"frames per second while panning: median {sorted(frames)[len(frames)//2]}, min {min(frames)}")
print(f"alert panel at the end: {open_alerts}")
