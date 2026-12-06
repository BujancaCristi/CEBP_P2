#!/usr/bin/env python3
"""
Demo-day load generator (owner: Cristi). Drives S1's public API with a few traders so that the
nightly report finds something: trends, a crash on one stock, bursts of buy-from-offer conflicts
(incidents) and heavy one-sided flow that pushes the market maker towards its inventory limit.

Standard library only. Usage:
    python load_day.py --s1 http://localhost:8081 --minutes 10 --traders 4
The first three traders are the demo seed's trader/trader2/trader3 (they own shares to sell); any more are
registered on the fly (trader-load-N / Load1234!). Ctrl-C stops it.
"""
import argparse
import json
import random
import threading
import time
import urllib.error
import urllib.request

ap = argparse.ArgumentParser()
ap.add_argument("--s1", default="http://localhost:8081")
ap.add_argument("--minutes", type=float, default=10)
ap.add_argument("--traders", type=int, default=4)
ap.add_argument("--rate", type=float, default=2.0, help="orders per second per trader")
ap.add_argument("--seed", type=int, default=None)
ap.add_argument("--no-seeded", action="store_true", help="register new traders instead of using trader/trader2/trader3")
args = ap.parse_args()
rnd = random.Random(args.seed)


def call(method, path, body=None, token=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(args.s1 + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            txt = r.read().decode()
            return r.status, (json.loads(txt) if txt else None)
    except urllib.error.HTTPError as e:
        txt = e.read().decode()
        try:
            return e.code, json.loads(txt)
        except ValueError:
            return e.code, txt


# The demo seed's traders own 1 000 shares of every stock, so they can sell (the "crash" needs sellers).
# Freshly registered traders only have cash; they are added when --traders asks for more than these.
SEEDED = [("trader", "trader-password"), ("trader2", "trader-password"), ("trader3", "trader-password")]


def login(i):
    if i < len(SEEDED) and not args.no_seeded:
        user = {"username": SEEDED[i][0], "password": SEEDED[i][1]}
    else:
        user = {"username": f"trader-load-{i}", "password": "Load1234!", "email": f"load{i}@example.com"}
        call("POST", "/api/auth/register", user)
    st, body = call("POST", "/api/auth/login", {"username": user["username"], "password": user["password"]})
    if st != 200:
        raise SystemExit(f"login failed for {user['username']}: {st} {body}")
    return body.get("token") or body.get("accessToken")


tokens = [login(i) for i in range(args.traders)]
st, stocks = call("GET", "/api/stocks", token=tokens[0])
if st != 200 or not stocks:
    raise SystemExit(f"no stocks: {st} {stocks}")
symbols = [s["symbol"] for s in stocks]
tick = {s["symbol"]: float(s.get("tickSize", 0.01)) for s in stocks}
last = {s["symbol"]: float(s.get("value") or s.get("lastPrice") or 10) for s in stocks}

# Scenario: one stock trends up, one crashes, one is noisy; the rest drift.
roles = {}
for i, sym in enumerate(symbols):
    roles[sym] = ["up", "crash", "noisy"][i] if i < 3 else "drift"
print("scenario:", roles)

stats = {"orders": 0, "rejected": 0, "buys": 0, "conflicts": 0, "errors": 0}
lock = threading.Lock()
stop = time.time() + args.minutes * 60


def bump(k):
    with lock:
        stats[k] += 1


seen_errors = {}


def http_error(what, st, body):
    """Counts an HTTP error and prints the first 3 of each (action, status) so failures are visible."""
    bump("errors")
    key = (what, st)
    with lock:
        seen_errors[key] = seen_errors.get(key, 0) + 1
        n = seen_errors[key]
    if n <= 3:
        print(f"  {what} -> HTTP {st}: {str(body)[:300]}")


def round_tick(sym, price):
    t = tick[sym]
    return round(round(price / t) * t, 4)


def drift(sym, elapsed_frac):
    role = roles[sym]
    if role == "up":
        return 1 + 0.004 + rnd.gauss(0, 0.004)
    if role == "crash":
        return (0.97 if 0.4 < elapsed_frac < 0.6 else 1) * (1 + rnd.gauss(0, 0.003))
    if role == "noisy":
        return 1 + rnd.gauss(0, 0.02)
    return 1 + rnd.gauss(0, 0.002)


def trader(idx, token):
    while time.time() < stop:
        try:
            step(token)
        except Exception as e:  # one odd response must not stop this trader
            bump("errors")
            print("trader", idx, "error:", repr(e))
            time.sleep(0.5)


def step(token):
    if True:
        frac = 1 - (stop - time.time()) / (args.minutes * 60)
        sym = rnd.choice(symbols)
        last[sym] = max(tick[sym], last[sym] * drift(sym, frac))
        price = round_tick(sym, last[sym] * (1 + rnd.gauss(0, 0.004)))
        # one-sided pressure on the trending stocks pushes the bot's inventory
        side = "BUY" if (roles[sym] == "up" and rnd.random() < 0.7) or (roles[sym] != "up" and rnd.random() < 0.5) else "SELL"
        if roles[sym] == "crash" and 0.4 < frac < 0.6:
            side = "SELL"
        qty = rnd.choice([10, 20, 50, 100])
        action = rnd.random()
        if action < 0.25:
            # buy-from-offer, deliberately with a stale version sometimes -> 409 incidents
            st, offers = call("GET", f"/api/offers?symbol={sym}", token=token)
            # S1 answers a list, or a page {"content": [...]}; an offer's id is "orderId"
            items = (offers.get("content") or offers.get("items") or []) if isinstance(offers, dict) else offers
            if st == 200 and items:
                off = rnd.choice(items)
                seen = off["version"] - (1 if rnd.random() < 0.3 else 0)
                st, body = call("POST", f"/api/offers/{off.get('orderId', off.get('id'))}/buy",
                                {"qty": min(qty, off["remainingQty"]), "maxPrice": off["price"], "seenVersion": seen}, token)
                if st in (200, 409):
                    bump("buys" if st == 200 else "conflicts")
                else:
                    http_error("buy offer", st, body)
        else:
            otype = "MARKET" if rnd.random() < 0.15 else "LIMIT"
            body = {"symbol": sym, "side": side, "type": otype, "qty": qty}
            if otype == "LIMIT":
                body["price"] = price
            st, resp = call("POST", "/api/orders", body, token)
            if st == 202:
                bump("orders")
                if rnd.random() < 0.2 and isinstance(resp, dict) and "id" in resp:
                    call("DELETE", f"/api/orders/{resp['id']}", token=token)
            elif st == 422:
                bump("rejected")
            else:
                http_error(f"{otype} {side} order", st, resp)
        time.sleep(max(0.01, rnd.expovariate(args.rate)))


threads = [threading.Thread(target=trader, args=(i, t), daemon=True) for i, t in enumerate(tokens)]
for t in threads:
    t.start()
try:
    while any(t.is_alive() for t in threads):
        time.sleep(5)
        with lock:
            print(time.strftime("%H:%M:%S"), stats)
except KeyboardInterrupt:
    pass
print("done", stats)
