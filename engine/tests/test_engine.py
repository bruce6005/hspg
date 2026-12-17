from fastapi.testclient import TestClient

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


def test_seat_view_hides_other_hands():
    gid = c.post("/games", json={"seed": 7}).json()["id"]
    s = c.get(f"/games/{gid}/seats/0").json()
    assert s["needs_action"] and s["legal"]
    assert "hand" in s["view"]["me"]
    assert all("hand" not in o and "shop" not in o for o in s["view"]["opponents"])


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
