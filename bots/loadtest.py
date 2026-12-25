"""Load test: many bots play practice games at once and we time the server's answers.

    python bots/loadtest.py --url ws://localhost:8082/play --bots 50 --seconds 60

Each bot needs its own key. Keys are "load-key-<n>" for bots "load<n>"; start the server with a
matching ARENA_BOT_KEYS (print one with --print-keys 200). Never use these keys on a public server.

Measured per action: the time from sending an action to receiving the answer to it (the next
state, a rejection, or the end of the turn or game). Every practice table also has seven built-in
bots, so one bot here is one table of eight on the server.
"""
import argparse
import asyncio
import json
import statistics
import time

import websockets


def pick(legal):
    """Same simple policy as example_bot.py: choose, play, buy, otherwise end the turn."""
    for prefix in ("Choose", "Play", "Buy"):
        for a in legal:
            if a["name"].startswith(prefix):
                return a["id"]
    for a in legal:
        if a["name"] == "EndTurn":
            return a["id"]
    return legal[0]["id"]


async def bot(n, url, stop_at, out):
    try:
        async with websockets.connect(url, max_size=None) as ws:
            await ws.send(json.dumps({"type": "hello", "key": f"load-key-{n}"}))
            sent = None
            while time.monotonic() < stop_at:
                try:
                    m = json.loads(await asyncio.wait_for(ws.recv(), timeout=max(0.1, stop_at - time.monotonic())))
                except asyncio.TimeoutError:
                    break
                t = m.get("type")
                if t == "ping":
                    await ws.send(json.dumps({"type": "pong", "t": m.get("t")}))
                    continue
                if sent is not None and t in ("state", "rejected", "turn_forced", "game_over", "game_aborted"):
                    out["latency"].append(time.monotonic() - sent)
                    sent = None
                if t in ("game_over", "game_aborted") or (t == "welcome" and not m.get("resumed")):
                    out["games"] += t == "game_over"
                    out["aborted"] += t == "game_aborted"
                    await ws.send(json.dumps({"type": "ready", "mode": "practice"}))
                elif t == "state":
                    out["bytes"] += len(json.dumps(m))
                    await ws.send(json.dumps({"type": "action", "seq": m["seq"], "action": pick(m["legal"])}))
                    sent = time.monotonic()
                elif t == "rejected":
                    out["rejected"] += 1
                elif t == "turn_forced":
                    out["forced"] += 1
                elif t == "error":
                    out["errors"].append(m.get("reason"))
    except Exception as e:  # a refused or dropped connection is a result, not a crash
        out["errors"].append(type(e).__name__ + ": " + str(e)[:80])


async def run(url, bots, seconds):
    out = {"latency": [], "games": 0, "aborted": 0, "rejected": 0, "forced": 0, "bytes": 0, "errors": []}
    stop_at = time.monotonic() + seconds
    await asyncio.gather(*(bot(n, url, stop_at, out) for n in range(1, bots + 1)))
    lat = sorted(out["latency"])
    q = lambda p: lat[min(len(lat) - 1, int(len(lat) * p))] * 1000 if lat else float("nan")
    return {
        "bots": bots, "seconds": seconds, "actions": len(lat), "actions_per_s": round(len(lat) / seconds, 1),
        "p50_ms": round(q(0.50), 1), "p95_ms": round(q(0.95), 1), "p99_ms": round(q(0.99), 1),
        "mean_ms": round(statistics.fmean(lat) * 1000, 1) if lat else None,
        "games_finished": out["games"], "aborted": out["aborted"], "rejected": out["rejected"],
        "turns_forced": out["forced"], "mb_received": round(out["bytes"] / 1e6, 1),
        "errors": len(out["errors"]), "first_errors": sorted(set(out["errors"]))[:3],
    }


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="ws://localhost:8082/play")
    ap.add_argument("--bots", type=int, default=20)
    ap.add_argument("--seconds", type=int, default=60)
    ap.add_argument("--print-keys", type=int, metavar="N", help="print ARENA_BOT_KEYS for N bots and exit")
    a = ap.parse_args()
    if a.print_keys:
        print(",".join(f"load{n}:load-key-{n}" for n in range(1, a.print_keys + 1)))
    else:
        print(json.dumps(asyncio.run(run(a.url, a.bots, a.seconds)), ensure_ascii=False))
