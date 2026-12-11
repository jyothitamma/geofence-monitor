#!/usr/bin/env python3
"""Viewport query latency: GET /api/v1/assets?bbox=... through the load balancer.

Picks random map viewports in the monitored area sized so that up to 1,000 assets match,
sends N requests (sequential and with 4 parallel clients), prints p50/p95/p99 and the
match counts. Usage:  OP_USER=op01 OP_PASSWORD=... python3 tools/bench/viewport_latency.py [base_url] [n]
"""
import json, os, random, statistics, sys, time, urllib.request
from concurrent.futures import ThreadPoolExecutor

base = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
n = int(sys.argv[2]) if len(sys.argv) > 2 else 400
req = urllib.request.Request(base + "/api/v1/auth/login", method="POST", headers={"Content-Type": "application/json"},
                             data=json.dumps({"username": os.environ["OP_USER"], "password": os.environ["OP_PASSWORD"]}).encode())
token = json.load(urllib.request.urlopen(req))["accessToken"]
random.seed(7)

BIG = False

def one(_):
    if BIG:   # viewports large enough that at least 1,000 assets match (the limit): worst case
        w = random.uniform(9.0, 12.0)
        lon, lat, h = random.uniform(166, 178 - w), random.uniform(30, 33), 9.0
        url = f"{base}/api/v1/assets?bbox={lon:.4f},{lat:.4f},{lon + w:.4f},{lat + h:.4f}&limit=1000"
        r = urllib.request.Request(url, headers={"Authorization": "Bearer " + token})
        t = time.perf_counter()
        body = urllib.request.urlopen(r).read()
        return (time.perf_counter() - t) * 1000, len(json.loads(body)["items"])
    w = random.uniform(1.5, 5.0)
    h = w * 0.6
    lon = random.uniform(166, 178 - w)
    lat = random.uniform(30, 42 - h)
    url = f"{base}/api/v1/assets?bbox={lon:.4f},{lat:.4f},{lon + w:.4f},{lat + h:.4f}&limit=1000"
    r = urllib.request.Request(url, headers={"Authorization": "Bearer " + token})
    t = time.perf_counter()
    body = urllib.request.urlopen(r).read()
    ms = (time.perf_counter() - t) * 1000
    return ms, len(json.loads(body)["items"])

def report(name, results):
    ms = sorted(x[0] for x in results)
    counts = [x[1] for x in results]
    q = lambda p: ms[min(len(ms) - 1, int(p * len(ms)))]
    print(f"{name}: n={len(ms)} p50={q(0.50):.1f}ms p95={q(0.95):.1f}ms p99={q(0.99):.1f}ms "
          f"matches: median={statistics.median(counts):.0f} max={max(counts)}")

for _ in range(20): one(0)          # warm-up
report("sequential", [one(i) for i in range(n)])
with ThreadPoolExecutor(4) as ex:
    report("4 parallel clients", list(ex.map(one, range(n))))
BIG = True
report("sequential, 1,000 matching", [one(i) for i in range(n)])
with ThreadPoolExecutor(4) as ex:
    report("4 parallel clients, 1,000 matching", list(ex.map(one, range(n))))
