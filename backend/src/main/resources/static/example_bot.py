"""Example bot for bg-arena. Connects, plays games, prints what it sees.

    python example_bot.py --key dev-key-alice --mode practice --games 1 --policy simple

Write your own bot by replacing `choose`: it gets one `state` message and returns an action id
taken from state["legal"].
"""
import argparse
import asyncio
import json
import random

import websockets


def choose_random(state, rng):
    legal = state["legal"]
    end = [a for a in legal if a["name"] == "EndTurn"]
    # End the turn one time in five when allowed, so a turn does not go on for ever.
    if end and rng.random() < 0.2:
        return end[0]["id"]
    return rng.choice(legal)["id"]


def choose_simple(state, rng):
    """Pick a choice, play what is in hand, buy what it can afford, otherwise end the turn."""
    legal = state["legal"]
    for prefix in ("Choose", "Play", "Buy"):
        hits = [a for a in legal if a["name"].startswith(prefix)]
        if hits:
            return hits[0]["id"]
    end = [a for a in legal if a["name"] == "EndTurn"]
    return end[0]["id"] if end else rng.choice(legal)["id"]


POLICIES = {"random": choose_random, "simple": choose_simple}


def describe(state):
    me = state["view"]["me"]
    hero = (me.get("hero") or {}).get("name", "?")
    board = ", ".join(f'{m.get("name")} {m.get("atk")}/{m.get("hp")}' for m in me.get("board", []))
    return (f'turn {state["turn"]:>2} {state["phase"]:<11} {hero}: hp {me.get("health")}+{me.get("armor")} '
            f'tier {me.get("tier")} gold {me.get("gold")} | board [{board}] | '
            f'{len(state["legal"])} legal, {state["seconds_left"]:.0f}s left')


async def run(args):
    rng = random.Random(args.seed)
    choose = POLICIES[args.policy]
    played = 0
    async with websockets.connect(args.url, max_size=8 * 1024 * 1024) as ws:
        await ws.send(json.dumps({"type": "hello", "key": args.key}))
        last_turn = None
        async for raw in ws:
            m = json.loads(raw)
            t = m["type"]
            if t == "welcome":
                print(f'connected as {m["bot"]}; {m["turn_seconds"]}s per turn; resumed={m["resumed"]}')
                if not m["resumed"]:
                    await ws.send(json.dumps({"type": "ready", "mode": args.mode}))
            elif t == "queued":
                print(f'waiting for a table ({m["waiting"]}/{m["needed"]} bots)')
            elif t == "game_start":
                print(f'game {m["game"]} started: seat {m["seat"]}, seed {m["seed"]}, seats {m["seats"]}')
                last_turn = None
            elif t == "state":
                if (m["turn"], m["phase"]) != last_turn or args.verbose:
                    print(describe(m))
                    last_turn = (m["turn"], m["phase"])
                if args.think:
                    await asyncio.sleep(args.think)
                action = choose(m, rng)
                if args.verbose:
                    name = next(a["name"] for a in m["legal"] if a["id"] == action)
                    print(f"    -> {name}")
                await ws.send(json.dumps({"type": "action", "seq": m["seq"], "action": action}))
            elif t == "ping":
                await ws.send(json.dumps({"type": "pong"}))
            elif t in ("rejected", "turn_forced", "error"):
                print(f"{t}: {m.get('reason')}")
            elif t in ("game_over", "game_aborted"):
                print(f'{t}: placement {m.get("placement")} {m.get("reason", "")}')
                played += 1
                if played >= args.games:
                    return
                await ws.send(json.dumps({"type": "ready", "mode": args.mode}))


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--url", default="ws://127.0.0.1:8080/play")
    p.add_argument("--key", required=True)
    p.add_argument("--mode", choices=["practice", "ranked"], default="practice")
    p.add_argument("--policy", choices=sorted(POLICIES), default="simple")
    p.add_argument("--games", type=int, default=1)
    p.add_argument("--seed", type=int, default=0)
    p.add_argument("--think", type=float, default=0.0, help="seconds to wait before each action")
    p.add_argument("--verbose", action="store_true")
    asyncio.run(run(p.parse_args()))
