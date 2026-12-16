import concurrent.futures
import time
import urllib.request
import urllib.error

BASE = "http://127.0.0.1:8089/api"

def hit(path, method="GET"):
    req = urllib.request.Request(BASE + path, method=method)
    if method == "POST":
        req.data = b""
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, len(resp.read())
    except urllib.error.HTTPError as e:
        return e.code, 0
    except Exception as e:
        return str(e), 0

def main():
    print("Seeding orders...")
    for item in ["laptop", "keyboard", "monitor", "mouse", "dock"]:
        print("POST /orders:", hit(f"/orders?item={item}&quantity=2", "POST"))

    paths = [
        "/health",
        "/orders",
        "/external",
        "/slow?delayMs=350",
        "/slow?delayMs=900",
        "/sql-error",
        "/error",
        "/memory-pressure?megabytes=24",
        "/thread-activity",
    ]
    print("Running sequential pass...")
    for p in paths:
        print(p, "->", hit(p))

    print("Running concurrent burst (24 requests)...")
    burst = ["/orders", "/external", "/health", "/slow?delayMs=250", "/thread-activity", "/error", "/sql-error"] * 4
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        results = list(ex.map(hit, burst))
    print("Burst completed:", len(results), "requests")
    time.sleep(2)

if __name__ == "__main__":
    main()
