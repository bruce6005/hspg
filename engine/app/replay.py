"""Turns a finished game (seed + action log) into what the replay page shows for one seat:
every decision with the cards before and after it, and each combat frame by frame.

Nothing here knows any rules. The game is re-run in the simulator with its combat recording
switched on, and the seat's own view is read after each of its actions.
"""
import json
import re

import taverngym as tg

SEATS = 8
_PREFIX = re.compile(r"^\[t\d+\]\s*")
_INDEX = re.compile(r"\d+")


def _strip(line: str) -> str:
    return _PREFIX.sub("", line)


class _Builder:
    def __init__(self, seed: int, log: list[list[int]], seat: int):
        self.seed = seed
        self.log = log
        self.seat = seat
        self.cards: dict[str, dict] = {}  # static card facts, sent once
        self.turns: dict[int, dict] = {}
        self.mine = re.compile(rf"^\[t\d+\]\s+(↳ )?p{seat}\b")

    def card(self, c: dict | None) -> dict | None:
        """The part of a card that changes during a game; the rest goes into self.cards."""
        if not c or not c.get("id"):
            return None
        cid = c["id"]
        if cid not in self.cards:
            self.cards[cid] = {
                "name": c.get("name"),
                "zh": c.get("name_zh"),
                "text": c.get("text_zh") or c.get("text") or "",
                "tier": c.get("tier") or 0,
                "races": c.get("races") or [],
                "kind": c.get("type") or c.get("kind") or "minion",
            }
        out = {"id": cid}
        for key in ("eid", "atk", "hp", "price", "cost"):
            if c.get(key) is not None:
                out[key] = c[key]
        if c.get("golden"):
            out["golden"] = True
        if c.get("frozen"):
            out["frozen"] = True
        if c.get("keywords"):
            out["kw"] = c["keywords"]
        return out

    def cards_of(self, items) -> list[dict]:
        return [m for m in (self.card(c) for c in items or []) if m]

    @staticmethod
    def options(me: dict) -> list:
        """What a pending choice offers. A target choice lists entity ids; the cards are looked up."""
        pending = me.get("pending") or {}
        if pending.get("kind") == "target":
            by_eid = {c.get("eid"): c for zone in ("board", "shop", "hand") for c in me.get(zone) or []}
            return [by_eid.get(e) or {} for e in pending.get("targets") or []]
        return pending.get("options") or []

    def snap(self, view: dict) -> dict:
        me = view["me"]
        pending = me.get("pending")
        return {
            "gold": me.get("gold"),
            "max_gold": me.get("max_gold"),
            "tier": me.get("tier"),
            "health": me.get("health"),
            "armor": me.get("armor"),
            "upgrade_price": me.get("upgrade_price"),
            "board": self.cards_of(me.get("board")),
            "hand": self.cards_of(me.get("hand")),
            "shop": self.cards_of(me.get("shop")),
            # Options keep their position (Choose(i) is the i-th one), so an unknown one stays as null.
            "pending": {"kind": pending.get("kind"), "options": [self.card(c) for c in self.options(me)]}
            if pending else None,
        }

    def subject(self, name: str, view: dict) -> tuple[str, dict | None]:
        """Which card an action touches, looked up in the view from just before it."""
        me = view["me"]
        kind = re.match(r"[A-Za-z]+", name).group(0)
        nums = [int(n) for n in _INDEX.findall(name)]
        first = nums[0] if nums else -1

        def at(items):
            return items[first] if items and 0 <= first < len(items) else None

        if kind == "Buy":
            return kind, self.card(at(me.get("shop")))
        if kind in ("Sell", "Activate", "Move"):
            return kind, self.card(at(me.get("board")))
        if kind in ("Play", "Magnetize"):
            return kind, self.card(at(me.get("hand")))
        if kind == "Choose":
            return kind, self.card(at(self.options(me)))
        if kind == "HeroPower":
            return kind, self.card(at(me.get("hero_powers")) or me.get("hero_power"))
        return kind, None

    def bucket(self, turn: int) -> dict:
        if turn not in self.turns:
            self.turns[turn] = {"turn": turn, "start": None, "steps": [], "combat": None, "lobby": None}
        return self.turns[turn]

    def combat(self, c: dict) -> dict:
        side = 0 if c["a"] == self.seat else 1
        frames = []
        for f in c["frames"]:
            boards = [self.cards_of(b) for b in f["boards"]]
            if side == 1:
                boards.reverse()
            frames.append({"attacks": f["attacks"], "boards": boards, "log": [_strip(x) for x in f["log"]][:40]})
        winner = c["winner"]
        return {
            "opponent": c["b"] if side == 0 else c["a"],
            "result": "tie" if winner not in (0, 1) else ("win" if winner == side else "loss"),
            "damage": c["damage"],
            "truncated": bool(c.get("truncated")),
            "frames": frames,  # boards[0] is always this seat
        }

    @staticmethod
    def lobby(view: dict) -> list[dict]:
        me = view["me"]
        rows = [{"seat": view["seat"], "health": me.get("health"), "armor": me.get("armor"),
                 "tier": me.get("tier"), "placement": me.get("placement")}]
        for o in view.get("opponents", []):
            rows.append({"seat": o.get("id"), "health": o.get("health"), "armor": o.get("armor"),
                         "tier": o.get("tier"), "placement": o.get("placement")})
        return sorted(rows, key=lambda r: r["seat"])

    def run(self) -> dict:
        # Two copies of the game run side by side. A view of a recording game carries every combat
        # frame of the last turn and is slow to produce, so the recording copy is read once per
        # turn (combats, log lines) and the plain copy after each of this seat's actions.
        g = tg.Game(seed=self.seed)
        rec = tg.Game(seed=self.seed)
        rec.set_record_log(True)
        seat = self.seat
        view = None  # this seat's view, kept while the turn does not change
        last = None
        for s, a in self.log:
            turn = g.turn
            if s == seat:
                if view is None:
                    view = json.loads(g.view(seat))
                b = self.bucket(turn)
                if b["start"] is None:
                    b["start"] = self.snap(view)
                name = tg.action_name(a)
                kind, card = self.subject(name, view)
                seen = len(rec.log())
            g.step(s, a)  # raises ValueError when the log does not belong to this seed
            rec.step(s, a)
            moved_on = g.turn != turn or g.is_over()
            if s == seat:
                step = {"name": name, "kind": kind, "card": card, "after": None, "log": []}
                if not moved_on:  # otherwise the view already shows the next turn
                    view = json.loads(g.view(seat))
                    step["after"] = self.snap(view)
                    step["log"] = [_strip(x) for x in rec.log()[seen:] if self.mine.match(x)][:30]
                b["steps"].append(step)
            if moved_on:
                last = json.loads(rec.view(seat))
                for c in last["combats"]:
                    if c["turn"] == turn and seat in (c["a"], c["b"]) and self.bucket(turn)["combat"] is None:
                        self.bucket(turn)["combat"] = self.combat(c)
                if turn in self.turns:
                    self.turns[turn]["lobby"] = self.lobby(last)
                view = None
        if last is None:
            last = json.loads(g.view(seat))
        heroes = {last["seat"]: self.card(last["me"].get("hero"))}
        for o in last.get("opponents", []):
            heroes[o.get("id")] = self.card(o.get("hero"))
        return {
            "seat": seat,
            "seed": self.seed,
            "rules": tg.game_version(),
            "over": g.is_over(),
            "placements": list(g.placements()),
            "heroes": [heroes.get(i) for i in range(SEATS)],
            "turns": [self.turns[t] for t in sorted(self.turns)],
            "cards": self.cards,
        }


def build(seed: int, log: list[list[int]], seat: int) -> dict:
    return _Builder(seed, log, seat).run()


# ---------- per-turn summary of all eight seats, for the statistics page ----------

_TRACK_SUFFIXES = ("_atk", "_hp", "_bonus")


def _tracks(stats: dict) -> dict:
    """The simulator's running bonuses (blood gem size, undead attack, ...) that are not zero."""
    return {k: v for k, v in (stats or {}).items()
            if k.endswith(_TRACK_SUFFIXES) and isinstance(v, int) and not isinstance(v, bool) and v}


def _board(cards: list) -> dict:
    return {"n": len(cards), "atk": sum(c.get("atk") or 0 for c in cards), "hp": sum(c.get("hp") or 0 for c in cards)}


def summary(seed: int, log: list[list[int]]) -> dict:
    """One row per turn and seat: the board it took into combat, whom it met and how that went,
    and after the turn its health, tavern tier and running bonuses."""
    g = tg.Game(seed=seed)
    rec = tg.Game(seed=seed)  # a second copy with combat recording on, read once per turn
    rec.set_record_log(True)
    turns = []
    heroes = [None] * SEATS
    out_at = [None] * SEATS  # the turn in which each seat was knocked out
    for s, a in log:
        turn = g.turn
        g.step(s, a)  # raises ValueError when the log does not belong to this seed
        rec.step(s, a)
        if g.turn == turn and not g.is_over():
            continue
        if turn == 0:
            continue  # the hero pick has no combat
        rows = [None] * SEATS
        for c in json.loads(rec.view(0))["combats"]:
            if c["turn"] != turn or not c["frames"]:
                continue
            boards = c["frames"][0]["boards"]
            for side, seat in enumerate((c["a"], c["b"])):
                other = (c["b"], c["a"])[side]
                if seat is None or out_at[seat] is not None:
                    continue  # a knocked-out seat only lends its last board
                winner = c["winner"]
                rows[seat] = {
                    **_board(boards[side]),
                    "opp": other,
                    "opp_n": len(boards[1 - side]),
                    "opp_atk": _board(boards[1 - side])["atk"],
                    "opp_hp": _board(boards[1 - side])["hp"],
                    "result": "tie" if winner not in (0, 1) else ("win" if winner == side else "loss"),
                    "damage": c["damage"],
                }
        for seat in range(SEATS):
            if rows[seat] is None:
                continue
            me = json.loads(g.view(seat))["me"]
            hero = me.get("hero") or {}
            heroes[seat] = {"id": hero.get("id"), "name": hero.get("name"), "zh": hero.get("name_zh")}
            rows[seat].update(tier=me.get("tier"), health=me.get("health"), armor=me.get("armor"),
                              tracks=_tracks(me.get("stats")))
            if (me.get("placement") or 0) > 1:  # 1 is the winner, who is never knocked out
                out_at[seat] = turn
        turns.append({"turn": turn, "seats": rows})
    return {"rules": tg.game_version(), "over": g.is_over(), "placements": list(g.placements()),
            "heroes": heroes, "out_at": out_at, "turns": turns}
