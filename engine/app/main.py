"""Engine service: wraps the AutoTavern simulator (taverngym) behind a small internal HTTP API.

It holds no rules of its own. One process keeps the live games in memory; the backend is the
only caller. Every applied action is appended to the game's log, so a game can be replayed from
(seed, log).
"""
import hashlib
import json
import threading
import uuid
from collections import OrderedDict

import taverngym as tg
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel

from app import replay as replay_view

END_TURN = 0
SEATS = 8

app = FastAPI(title="bg-arena engine")
_games: dict[str, "Live"] = {}
_games_lock = threading.Lock()
_replays: "OrderedDict[str, dict]" = OrderedDict()  # finished games never change, so keep a few
_replays_lock = threading.Lock()
REPLAYS_KEPT = 32


class Live:
    def __init__(self, seed: int):
        self.seed = seed
        self.game = tg.Game(seed=seed)
        self.log: list[list[int]] = []  # [seat, action] in the order applied
        self.lock = threading.Lock()

    def apply(self, seat: int, action: int):
        self.game.step(seat, action)  # raises ValueError when illegal
        self.log.append([seat, action])

    def bot_turn(self, seat: int) -> int:
        n = 0
        while self.game.needs_action(seat) and n < 300:
            self.apply(seat, self.game.bot_action(seat))
            n += 1
        return n

    def force_end(self, seat: int) -> int:
        """End the seat's turn for it: EndTurn when legal, otherwise let the scripted bot resolve
        whatever is blocking (a pending choice) and try again."""
        n = 0
        while self.game.needs_action(seat) and n < 50:
            mask = self.game.legal_mask(seat)
            self.apply(seat, END_TURN if mask[END_TURN] else self.game.bot_action(seat))
            n += 1
        return n

    def status(self) -> dict:
        g = self.game
        return {
            "turn": g.turn,
            "over": g.is_over(),
            "needs": [bool(g.needs_action(p)) for p in range(SEATS)],
            "placements": list(g.placements()),
            "actions": len(self.log),
        }


def _live(gid: str) -> Live:
    live = _games.get(gid)
    if live is None:
        raise HTTPException(404, "no such game")
    return live


def _seat(seat: int):
    if not 0 <= seat < SEATS:
        raise HTTPException(404, "no such seat")


class NewGame(BaseModel):
    seed: int


class Act(BaseModel):
    action: int


class Replay(BaseModel):
    seed: int
    log: list[list[int]]


@app.get("/health")
def health():
    return {"ok": True, "engine": tg.version(), "rules": tg.game_version(),
            "actions": tg.N_ACTIONS, "live_games": len(_games)}


@app.post("/games")
def new_game(body: NewGame):
    gid = uuid.uuid4().hex[:12]
    live = Live(body.seed)
    with _games_lock:
        _games[gid] = live
    return {"id": gid, "seed": body.seed, **live.status()}


@app.get("/games/{gid}")
def game_status(gid: str):
    live = _live(gid)
    with live.lock:
        return live.status()


@app.get("/games/{gid}/log")
def game_log(gid: str):
    live = _live(gid)
    with live.lock:
        return {"seed": live.seed, "log": live.log, **live.status()}


@app.delete("/games/{gid}")
def drop_game(gid: str):
    with _games_lock:
        _games.pop(gid, None)
    return {"ok": True}


def _visible(view: dict) -> dict:
    """The simulator's view also carries every opponent's current board and the one it ended last
    turn with. A player only knows the board from their last meeting (seen_board), so drop those."""
    for o in view.get("opponents", []):
        o.pop("board", None)
        o.pop("last_board", None)
    return view


@app.get("/games/{gid}/seats/{seat}")
def seat_state(gid: str, seat: int):
    """What this seat may see, and what it may do right now."""
    _seat(seat)
    live = _live(gid)
    with live.lock:
        g = live.game
        mask = g.legal_mask(seat)
        needs = bool(g.needs_action(seat))
        return {
            "turn": g.turn,
            "over": g.is_over(),
            "needs_action": needs,
            "legal": [{"id": i, "name": tg.action_name(i)} for i, ok in enumerate(mask) if ok] if needs else [],
            "view": _visible(json.loads(g.view(seat))),
        }


@app.post("/games/{gid}/seats/{seat}/action")
def seat_action(gid: str, seat: int, body: Act):
    _seat(seat)
    live = _live(gid)
    with live.lock:
        if not live.game.needs_action(seat):
            raise HTTPException(409, "this seat has nothing to do right now")
        if not 0 <= body.action < tg.N_ACTIONS:
            raise HTTPException(409, "unknown action id")
        try:
            live.apply(seat, body.action)
        except ValueError as e:
            raise HTTPException(409, str(e))
        return live.status()


@app.post("/games/{gid}/seats/{seat}/bot-turn")
def seat_bot_turn(gid: str, seat: int):
    _seat(seat)
    live = _live(gid)
    with live.lock:
        n = live.bot_turn(seat)
        return {"applied": n, **live.status()}


@app.post("/games/{gid}/seats/{seat}/force-end")
def seat_force_end(gid: str, seat: int):
    _seat(seat)
    live = _live(gid)
    with live.lock:
        n = live.force_end(seat)
        return {"applied": n, **live.status()}


@app.post("/replay")
def replay(body: Replay):
    """Re-run a finished game from its seed and action log; used to check determinism."""
    live = Live(body.seed)
    try:
        for seat, action in body.log:
            live.apply(seat, action)
    except ValueError as e:
        raise HTTPException(409, f"log does not replay: {e}")
    return live.status()


@app.post("/replay/seats/{seat}")
def replay_seat(seat: int, body: Replay):
    """What the replay page shows for one seat: each decision with the cards around it, and every
    combat frame by frame."""
    _seat(seat)
    key = hashlib.sha1(json.dumps([body.seed, seat, body.log]).encode()).hexdigest()
    with _replays_lock:
        hit = _replays.get(key)
        if hit is not None:
            _replays.move_to_end(key)
            return hit
    try:
        out = replay_view.build(body.seed, body.log, seat)
    except ValueError as e:
        raise HTTPException(409, f"log does not replay: {e}")
    with _replays_lock:
        _replays[key] = out
        while len(_replays) > REPLAYS_KEPT:
            _replays.popitem(last=False)
    return out


@app.post("/replay/summary")
def replay_summary(body: Replay):
    """Per turn and seat: board strength, opponent, result, tier, health and running bonuses.
    The backend stores the answer with the game, so this runs once per game."""
    try:
        return replay_view.summary(body.seed, body.log)
    except ValueError as e:
        raise HTTPException(409, f"log does not replay: {e}")
