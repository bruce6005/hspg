"""Example bot for bg-arena. Connects, plays games, prints what it sees.

    python example_bot.py --name mybot --mode ranked            # no account: takes the name, keeps its key
    python example_bot.py --key dev-key-alice --mode practice   # with a key you already have

With --name, the key is kept in arena-keys.json next to this file. Whoever has that file is that bot.
If the `websockets` package is missing, it is installed into ./bg-arena-env, not into your system.

Write your own bot by replacing `choose`: it gets one `state` message and returns an action id
taken from state["legal"].
"""
import argparse
import asyncio
import json
import os
import random
import subprocess
import sys
import urllib.error
import urllib.request
import venv
from pathlib import Path

HERE = Path(__file__).resolve().parent
KEYS = HERE / "arena-keys.json"

try:
    import websockets
except ImportError:
    websockets = None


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
    return (f'seat {state["seat"]} turn {state["turn"]:>2} {state["phase"]:<11} {hero}: hp {me.get("health")}+{me.get("armor")} '
            f'tier {me.get("tier")} gold {me.get("gold")} | board [{board}] | '
            f'{len(state["legal"])} legal, {state["seconds_left"]:.0f}s left')


async def run(args):
    """Plays until args.games are finished. Returns False when the server does not know the key."""
    args.played, args.rng = 0, random.Random(args.seed)
    while True:
        try:
            done = await connection(args)
            if done is not None:
                return done
        except (OSError, websockets.WebSocketException):
            pass
        # The place in the queue, or a game in progress, is taken up again after reconnecting.
        print("not connected; trying again in 5 seconds", flush=True)
        await asyncio.sleep(5)


async def connection(args):
    """One connection. True: all games played; False: unknown key; None: lost, connect again."""
    choose, rng = POLICIES[args.policy], args.rng
    async with websockets.connect(args.url, max_size=8 * 1024 * 1024) as ws:
        await ws.send(json.dumps({"type": "hello", "key": args.key}))
        last_turn = {}  # per seat: in a ranked game this bot plays four of them
        async for raw in ws:
            m = json.loads(raw)
            t = m["type"]
            if t == "welcome":
                print(f'connected as {m["bot"]}; {m["turn_seconds"]}s per turn; resumed={m["resumed"]}')
                if not m["resumed"]:
                    await ws.send(json.dumps({"type": "ready", "mode": args.mode}))
            elif t == "queued":
                print(f'waiting for a table ({m["waiting"]}/{m["needed"]} bots); leave this running', flush=True)
            elif t == "game_start":
                print(f'game {m["game"]} started: seat {m["seat"]}, seed {m["seed"]}, seats {m["seats"]}')
                last_turn = {}
            elif t == "state":
                if (m["turn"], m["phase"]) != last_turn.get(m["seat"]) or args.verbose:
                    print(describe(m))
                    last_turn[m["seat"]] = (m["turn"], m["phase"])
                if args.think:
                    await asyncio.sleep(args.think)
                action = choose(m, rng)
                if args.verbose:
                    name = next(a["name"] for a in m["legal"] if a["id"] == action)
                    print(f"    -> {name}")
                await ws.send(json.dumps({"type": "action", "seq": m["seq"], "action": action}))
            elif t == "ping":
                await ws.send(json.dumps({"type": "pong"}))
            elif t == "error" and m.get("reason") == "unknown key":
                return False
            elif t == "error" and "newer connection" in m.get("reason", ""):
                sys.exit("this bot was started somewhere else; stopping here")
            elif t in ("rejected", "turn_forced", "error"):
                print(f"{t}: {m.get('reason')}")
            elif t in ("game_over", "game_aborted"):
                if "average" in m:
                    print(f'game_over: {m["result"]}, placements {m["placements"]}, average {m["average"]}')
                else:
                    print(f'{t}: placement {m.get("placement")} {m.get("reason", "")}')
                args.played += 1
                if args.played >= args.games:
                    return True
                await ws.send(json.dumps({"type": "ready", "mode": args.mode}))
    return None


def rerun_with_websockets():
    """Installs the one package this needs into its own environment and starts again from there."""
    env = HERE / "bg-arena-env"
    python = env / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    if Path(sys.prefix).resolve() == env.resolve():
        sys.exit("could not load websockets from ./bg-arena-env; delete that folder and try again")
    try:
        if subprocess.run([python, "-c", "import websockets"], capture_output=True).returncode:
            raise FileNotFoundError
    except OSError:
        print("first run: installing websockets into ./bg-arena-env ...", flush=True)
        try:
            venv.create(env, with_pip=True, clear=True)
            subprocess.run([python, "-m", "pip", "install", "-q", "--disable-pip-version-check", "websockets"], check=True)
        except (subprocess.CalledProcessError, OSError):
            sys.exit("could not set up ./bg-arena-env. On Ubuntu or Debian: sudo apt install python3-venv")
    sys.exit(subprocess.run([python, *sys.argv]).returncode)


REFUSED = {
    "name_taken": "this name is taken; choose another one (if it is yours, copy arena-keys.json from the computer that has it)",
    "bad_name": "a name is 2 to 20 letters, digits, _ or -",
    "too_many": "too many people are joining; try again in a minute",
    "closed": "this server needs a key: ask the organiser, then use --key",
}


def key_for(args, fresh=False):
    """The key saved for this name on this server, or a new one from the server."""
    saved = json.loads(KEYS.read_text()) if KEYS.exists() else {}
    slot = f"{args.name}@{args.url}"
    if slot in saved and not fresh:
        return saved[slot]
    site = args.url.replace("ws", "http", 1).rsplit("/play", 1)[0]
    request = urllib.request.Request(site + "/api/join", json.dumps({"name": args.name}).encode(),
                                     {"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=20) as r:
            saved[slot] = json.load(r)["key"]
    except urllib.error.HTTPError as e:
        try:
            code = json.load(e).get("error")
        except ValueError:
            code = None
        sys.exit(REFUSED.get(code, f"the server refused the name ({e.code})"))
    except OSError as e:
        sys.exit(f"cannot reach {site}: {e}")
    KEYS.touch(mode=0o600)
    KEYS.write_text(json.dumps(saved, indent=2))
    return saved[slot]


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--url", default="ws://127.0.0.1:8080/play")
    who = p.add_mutually_exclusive_group(required=True)
    who.add_argument("--name", help="play under this name without an account")
    who.add_argument("--key", help="play with a key you already have")
    p.add_argument("--mode", choices=["practice", "ranked", "mixed", "duel"], default="practice",
                   help="practice: built-in bots; ranked (or duel): two bots, four seats each; mixed: one seat each")
    p.add_argument("--policy", choices=sorted(POLICIES), default="simple")
    p.add_argument("--games", type=int, default=1)
    p.add_argument("--seed", type=int, default=0)
    p.add_argument("--think", type=float, default=0.0, help="seconds to wait before each action")
    p.add_argument("--verbose", action="store_true")
    args = p.parse_args()
    if websockets is None:
        rerun_with_websockets()
    if args.name:
        args.key = key_for(args)
    try:
        known = asyncio.run(run(args))
        if not known and args.name:  # the server was reset since the key was saved
            args.key = key_for(args, fresh=True)
            known = asyncio.run(run(args))
    except KeyboardInterrupt:
        sys.exit("stopped")
    if not known:
        sys.exit("the server does not know this key")
