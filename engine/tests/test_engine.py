from fastapi.testclient import TestClient

from app import main
from app.main import app

c = TestClient(app)


def play_all_bots(gid):
    for _ in range(2000):
        st = c.get(f"/games/{gid}").json()
        if st["over"]:
            return st
        for seat, needs in enumerate(st["needs"]):
            if needs:
                c.post(f"/games/{gid}/seats/{seat}/bot-turn")
    raise AssertionError("game did not finish")


def test_full_game_and_replay_is_deterministic():
    gid = c.post("/games", json={"seed": 42}).json()["id"]
    end = play_all_bots(gid)
    assert sorted(end["placements"]) == [1, 2, 3, 4, 5, 6, 7, 8]
    log = c.get(f"/games/{gid}/log").json()
    again = c.post("/replay", json={"seed": 42, "log": log["log"]}).json()
    assert again["over"] and again["placements"] == end["placements"]


def test_settings_are_followed_and_needed_for_the_replay():
    config = {"lobby_types": ["MURLOC", "DEMON", "UNDEAD", "PIRATE", "BEAST"], "hero_choices": 4,
              "lesser_trinket_turn": 6, "greater_trinket_turn": 9}
    gid = c.post("/games", json={"seed": 42, "config": config}).json()["id"]
    view = c.get(f"/games/{gid}/seats/0").json()["view"]
    assert set(view["lobby_races"]) == set(config["lobby_types"])
    assert len(view["me"]["pending"]["options"]) == 4
    end = play_all_bots(gid)
    log = c.get(f"/games/{gid}/log").json()["log"]
    again = c.post("/replay", json={"seed": 42, "log": log, "config": config}).json()
    assert again["over"] and again["placements"] == end["placements"]
    seat = c.post("/replay/seats/0", json={"seed": 42, "log": log, "config": config}).json()
    assert set(seat["races"]) == set(config["lobby_types"])
    options = [s["card"] for t in seat["turns"] for s in t["steps"] if s["kind"] == "Choose" and s["card"]]
    assert any(seat["cards"][o["id"]]["kind"].startswith("trinket") for o in options)
    assert c.post("/replay/summary", json={"seed": 42, "log": log, "config": config}).json()["placements"] == end["placements"]


def test_a_game_can_have_any_number_of_tribes():
    every = ["BEAST", "DEMON", "DRAGON", "ELEMENTAL", "MECHANICAL", "MURLOC", "PIRATE", "QUILBOAR", "UNDEAD", "ABERRATION"]
    for tribes in (["QUILBOAR"], ["DEMON", "MURLOC"], every):
        config = {"lobby_types": tribes, "lobby_races": len(tribes)}
        gid = c.post("/games", json={"seed": 5, "config": config}).json()["id"]
        assert set(c.get(f"/games/{gid}/seats/0").json()["view"]["lobby_races"]) == set(tribes)
        for seat in range(8):
            c.post(f"/games/{gid}/seats/{seat}/bot-turn")
        if len(tribes) == 1:  # the tavern offers no other single type
            races = [m["races"] for seat in range(8) for m in c.get(f"/games/{gid}/seats/{seat}").json()["view"]["me"]["shop"]]
            assert all(not r or tribes[0] in r or "ALL" in r for r in races)
        assert sorted(play_all_bots(gid)["placements"]) == [1, 2, 3, 4, 5, 6, 7, 8]


def test_unknown_settings_are_refused():
    assert c.post("/games", json={"seed": 1, "config": {"lobby_types": ["CAT"]}}).status_code == 409
    assert c.post("/games", json={"seed": 1, "config": {"no_such_setting": 1}}).status_code == 409


def test_ready_made_states_say_the_same_as_the_simulators_own_view():
    """The bot is sent text the simulator wrote itself. It must be the whole view without the boards
    the others have now, at every decision of a game, with and without settings."""
    for seed, config in ((42, None), (7, {"hero_choices": 4, "lesser_trinket_turn": 6, "greater_trinket_turn": 9})):
        gid = c.post("/games", json={"seed": seed, "config": config}).json()["id"]
        seen = 0
        while not c.get(f"/games/{gid}").json()["over"]:
            for seat in range(8):
                r = c.get(f"/games/{gid}/seats/{seat}/state")
                while r.status_code == 200:
                    state = r.json()
                    whole = c.get(f"/games/{gid}/seats/{seat}").json()
                    assert whole["needs_action"]
                    assert state == {"turn": whole["turn"], "phase": whole["view"]["phase"],
                                     "legal": whole["legal"], "view": whole["view"]}
                    seen += 1
                    action = main._games[gid].game.bot_action(seat)
                    r = c.post(f"/games/{gid}/seats/{seat}/action", json={"action": action})
                    after = r.json()
                    assert {k: v for k, v in after.items() if k != "state"} == c.get(f"/games/{gid}").json()
                    assert ("state" in after) == after["needs"][seat]
                    if "state" not in after:
                        break
                    assert list(after)[-1] == "state"  # the backend cuts it off there
                    r = c.get(f"/games/{gid}/seats/{seat}/state")
                    assert after["state"] == r.json()
        assert seen > 500
        assert c.get(f"/games/{gid}/seats/0/state").status_code == 204


def test_seat_view_hides_other_hands():
    gid = c.post("/games", json={"seed": 7}).json()["id"]
    s = c.get(f"/games/{gid}/seats/0").json()
    assert s["needs_action"] and s["legal"]
    assert "hand" in s["view"]["me"]
    assert all("hand" not in o and "shop" not in o for o in s["view"]["opponents"])


def test_seat_view_shows_only_the_opponent_boards_it_has_met():
    gid = c.post("/games", json={"seed": 42}).json()["id"]
    met = 0
    for _ in range(40):
        st = c.get(f"/games/{gid}").json()
        if st["over"] or st["turn"] > 5:
            break
        for o in c.get(f"/games/{gid}/seats/0").json()["view"]["opponents"]:
            assert "board" not in o and "last_board" not in o
            met += bool(o["seen_board"])
        for seat, needs in enumerate(st["needs"]):
            if needs:
                c.post(f"/games/{gid}/seats/{seat}/bot-turn")
    assert met > 0


def test_illegal_action_is_rejected_and_changes_nothing():
    gid = c.post("/games", json={"seed": 7}).json()["id"]
    before = c.get(f"/games/{gid}/log").json()["log"]
    r = c.post(f"/games/{gid}/seats/0/action", json={"action": 0})  # EndTurn during hero pick
    assert r.status_code == 409
    assert c.get(f"/games/{gid}/log").json()["log"] == before


def test_force_end_always_finishes_the_seat_turn():
    gid = c.post("/games", json={"seed": 7}).json()["id"]
    st = c.post(f"/games/{gid}/seats/0/force-end").json()
    assert st["needs"][0] is False


def test_seat_replay_shows_decisions_and_combat_frames():
    gid = c.post("/games", json={"seed": 42}).json()["id"]
    end = play_all_bots(gid)
    log = c.get(f"/games/{gid}/log").json()["log"]
    r = c.post("/replay/seats/3", json={"seed": 42, "log": log}).json()
    assert r["over"] and r["placements"] == end["placements"]
    assert len(r["heroes"]) == 8 and all(h and h["id"] in r["cards"] for h in r["heroes"])

    turns = r["turns"]
    assert turns[0]["turn"] == 0 and turns[0]["steps"][0]["kind"] == "Choose"
    assert turns[0]["steps"][0]["card"]["id"] == r["heroes"][3]["id"]  # the hero that was picked
    steps = [s for t in turns for s in t["steps"]]
    assert len(steps) == sum(1 for seat, _ in log if seat == 3)

    # The card named by a Buy step is the one the simulator's own log says was bought.
    buys = [s for s in steps if s["kind"] == "Buy"]
    assert buys
    for s in buys:
        name = r["cards"][s["card"]["id"]]["name"]
        assert any(line.startswith(f"p3 buys {name}") for line in s["log"]), (name, s["log"])

    # Choose(i) always names the i-th option that was on offer.
    for t in turns:
        before = t["start"]
        for s in t["steps"]:
            if s["kind"] == "Choose" and s["card"]:
                assert before["pending"]["options"][int(s["name"][7:-1])]["id"] == s["card"]["id"]
            before = s["after"] or before

    fights = [t["combat"] for t in turns if t["combat"]]
    assert fights and all(f["frames"] for f in fights)
    for f in fights:
        assert f["result"] in ("win", "loss", "tie") and f["opponent"] != 3
        prev = f["frames"][0]
        for frame in f["frames"][1:]:
            alive = {m["eid"] for side in prev["boards"] for m in side}
            assert all(a in alive and b in alive for a, b in frame["attacks"])  # arrows have both ends
            prev = frame
    # boards[0] is the seat's own side: its first combat starts from the board it ended the turn with
    first = next(t for t in turns if t["combat"])
    mine = [s["after"] for s in first["steps"] if s["after"]][-1]["board"]
    assert [m["id"] for m in first["combat"]["frames"][0]["boards"][0]] == [m["id"] for m in mine]


def test_seat_replay_rejects_a_log_from_another_game():
    r = c.post("/replay/seats/0", json={"seed": 1, "log": [[0, 0]]})
    assert r.status_code == 409


def test_summary_has_a_row_for_every_seat_still_playing():
    gid = c.post("/games", json={"seed": 42}).json()["id"]
    end = play_all_bots(gid)
    log = c.get(f"/games/{gid}/log").json()["log"]
    s = c.post("/replay/summary", json={"seed": 42, "log": log}).json()
    assert s["placements"] == end["placements"] and all(s["heroes"])
    assert [t["turn"] for t in s["turns"]] == list(range(1, len(s["turns"]) + 1))
    first = s["turns"][0]["seats"]
    assert all(first) and all(r["tier"] == 1 or r["tier"] == 2 for r in first)
    for t in s["turns"]:
        for seat, r in enumerate(t["seats"]):
            if r is None:
                assert s["out_at"][seat] is not None and s["out_at"][seat] < t["turn"]
                continue
            assert r["result"] in ("win", "loss", "tie") and r["n"] <= 7
            other = t["seats"][r["opp"]] if r["opp"] is not None else None
            if other and other["opp"] == seat:  # two live seats met: each sees the other's board
                assert (r["opp_atk"], r["opp_hp"]) == (other["atk"], other["hp"])
                assert {r["result"], other["result"]} in ({"win", "loss"}, {"tie"})
    # the winner is the only seat never knocked out, and it matches the seat's own replay
    winner = end["placements"].index(1)
    assert s["out_at"][winner] is None
    mine = c.post(f"/replay/seats/{winner}", json={"seed": 42, "log": log}).json()
    for t in mine["turns"]:
        if t["combat"]:
            row = s["turns"][t["turn"] - 1]["seats"][winner]
            assert row["result"] == t["combat"]["result"] and row["damage"] == t["combat"]["damage"]
            assert row["n"] == len(t["combat"]["frames"][0]["boards"][0])
