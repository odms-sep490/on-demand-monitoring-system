"""Bounded HTTP read checks for the disposable Phase 5 lab. Never follows redirects."""
import concurrent.futures
import http.client
import json
import math
import os
from pathlib import Path
import re
import time


def read(role, route, expected=200):
    token = (Path(os.environ["ODMS_P5_LAB"]) / role).read_text("ascii").strip()
    conn = http.client.HTTPConnection("127.0.0.1", 56303, timeout=45)
    try:
        conn.request("GET", "/api/" + route, headers={"Authorization": "Bearer " + token})
        response = conn.getresponse()
        if response.status != expected:
            raise RuntimeError(f"{role} {route.split('/')[0]} HTTP {response.status}")
        if expected == 200:
            return json.loads(response.read())["data"]
    finally:
        conn.close()


def measure(label, check, workers, samples=40):
    def timed(_):
        start = time.perf_counter()
        check()
        return (time.perf_counter() - start) * 1000
    check()
    start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        times = sorted(pool.map(timed, range(samples)))
    rate = samples / (time.perf_counter() - start)
    print(f"{label} threads={workers} n={samples} p50={times[samples//2-1]:.1f}ms "
          f"p95={times[math.ceil(samples*.95)-1]:.1f}ms rps={rate:.1f}", flush=True)


def main():
    path = "order-intake?filter=ALL&page=0"
    def manager():
        page = read("MANAGER", path)
        if page["actor"] != "lab-MANAGER":
            raise RuntimeError("Unexpected principal")
        row, = [x for x in page["orders"] if x["code"] == "LAB-603"]
        if not re.fullmatch("snapshot-[0-9a-f-]{36}", row["id"]):
            raise RuntimeError("Not a lab order")
        return row
    order = manager()
    print("Manager stage", order["stage"], flush=True)
    read("CUSTOMER", path, 403)
    if read("ADMIN", path)["actor"] != "lab-ADMIN":
        raise RuntimeError("Admin identity mismatch")
    def customer():
        data = read("CUSTOMER", "order-progress/" + order["id"])
        if data["step"] != (0 if order["stage"] == "SUBMITTED" else 1):
            raise RuntimeError("Customer progress does not match manager")
    customer()
    print("Role isolation and progress OK", flush=True)
    if os.getenv("ODMS_P5_LOAD") == "1":
        for workers in [1, 4, 8]:
            measure("manager", manager, workers)
            measure("customer", customer, workers)


if __name__ == "__main__":
    main()
