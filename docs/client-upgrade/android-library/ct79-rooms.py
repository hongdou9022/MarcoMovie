"""CT-79 offline acceptance examples. UI decisions only, no client or service calls."""

import unittest
from itertools import permutations


A, B = ("A", "007"), ("B", "007")


class RoomPage:
    """Replay abstract events. New login, refresh and exit invalidate outstanding work."""

    def __init__(self):
        self.requests = 0
        self.rooms = ()
        self.playing = self.pending = self.notice = None
        self.loading = None
        self.ready = False

    def refresh(self, same_login=True):
        self.leave()
        if not same_login:
            self.rooms = ()
        self.loading = object()
        return self.loading

    def listed(self, load, rows=(), outcome="ok"):
        if load is None or load is not self.loading:
            return
        self.loading = None
        self.ready = outcome == "ok"
        if self.ready:
            self.rooms = tuple(dict.fromkeys(rows))
        elif outcome != "unavailable":
            self.rooms = ()
        self.notice = None if outcome == "ok" else outcome

    def leave(self):
        self.ready = False
        self.loading = self.pending = self.playing = self.notice = None

    def click(self, key):
        if not self.ready or key not in self.rooms:
            return None
        self.requests += 1
        self.playing = self.notice = None
        self.pending = (object(), key)  # A repeated click after a page rebuild is still a new request.
        return self.pending

    def complete(self, request, key, state="live", usable=True, remaining=1):
        if request is None or request != self.pending:
            return
        self.pending = None
        if key != request[1]:
            self.notice = "mismatch"
        elif state == "session-ended":
            self.ready = False
            self.rooms = ()
            self.notice = state
        elif state in ("denied", "removed"):
            self.rooms = tuple(row for row in self.rooms if row != key)
            self.notice = state
        elif state == "offline":
            self.notice = state
        elif state != "live" or not usable or remaining <= 0:
            self.notice = "no-stream"
        else:
            self.playing = key


def mobile_tabs(preferences, configured, selected):
    tv, platform = preferences
    tabs = ("T" if tv else "") + ("P" if platform and configured else "")
    return tabs, selected if selected and selected in tabs else tabs[:1] or "home"


class Acceptance(unittest.TestCase):
    def setUp(self):
        self.page = RoomPage()
        self.page.listed(self.page.refresh(), (A, B))

    def test_identity_and_click_only(self):
        p = self.page
        p.listed(p.refresh(), (A, B, A, ("A", "7")))
        self.assertEqual(p.rooms, (A, B, ("A", "7")))
        self.assertIsNone(p.click(("C", "007")))
        self.assertEqual(p.requests, 0)
        p.complete(p.click(A), B)
        self.assertEqual((p.playing, p.notice), (None, "mismatch"))
        p.complete(p.click(B), B)
        self.assertEqual((p.requests, p.playing), (2, B))

    def test_stop_overrides_media_and_retry_is_explicit(self):
        p = self.page
        pending = p.click(A)
        p.complete(pending, A, "offline")
        p.complete(pending, A)
        self.assertEqual((p.playing, p.notice, p.requests), (None, "offline", 1))
        p.complete(p.click(A), A)
        self.assertEqual((p.playing, p.notice, p.requests), (A, None, 2))

    def test_fail_closed(self):
        p = self.page
        for state, usable, left in [(1, True, 1), (2, True, 1), ("live", False, 1),
                                    ("live", True, 0), ("live", True, -1)]:
            with self.subTest(state=state, usable=usable, left=left):
                p.complete(p.click(A), A, state, usable, left)
                self.assertEqual((p.playing, p.notice), (None, "no-stream"))

    def test_room_denial_and_login_revocation(self):
        p = self.page
        for state in ("denied", "removed"):
            p.listed(p.refresh(), (A, B))
            p.complete(p.click(A), A, state)
            self.assertEqual((p.playing, p.notice, p.rooms), (None, state, (B,)))
            self.assertIsNone(p.click(A))
        p.complete(p.click(B), B, "session-ended")
        self.assertEqual((p.playing, p.notice, p.rooms), (None, "session-ended", ()))
        p.listed(p.refresh(), (A, B), "denied")
        self.assertIsNone(p.click(B))
        self.assertEqual(p.requests, 3)

    def test_late_success_cannot_replace_new_room(self):
        p = self.page
        first = p.click(A)
        p.complete(p.click(B), B)
        p.complete(first, A)
        self.assertEqual((p.playing, p.notice), (B, None))

    def test_switch_and_return_all_completion_orders(self):
        p = self.page
        for order in permutations(range(3)):
            requests = (p.click(A), p.click(B), p.click(A))
            replies = ((A, "offline"), (B, "live"), (A, "live"))
            for step, i in enumerate(order):
                p.complete(requests[i], *replies[i])
                self.assertEqual(p.playing, A if 2 in order[:step + 1] else None)
                self.assertIsNone(p.notice)
            self.assertEqual(p.playing, A)

    def test_leave_refresh_and_login_change(self):
        p = self.page
        pending = p.click(A)
        p.leave()
        rebuilt = RoomPage()
        rebuilt.listed(rebuilt.refresh(), (A,))
        current = rebuilt.click(A)
        rebuilt.complete(pending, A)
        self.assertIsNone(rebuilt.playing)
        rebuilt.complete(current, A)
        self.assertEqual(rebuilt.playing, A)
        p.complete(pending, A)
        self.assertIsNone(p.playing)
        self.assertIsNone(p.click(B))
        p.listed(p.refresh(), (A, B))
        pending = p.click(A)
        self.assertIsNotNone(pending)
        stale = p.refresh()
        p.listed(p.refresh(same_login=False), (B,))
        p.listed(stale, (A, B))
        p.complete(pending, A)
        self.assertEqual((p.rooms, p.playing), ((B,), None))
        self.assertIsNone(p.click(A))
        p.complete(p.click(B), B)
        self.assertEqual(p.playing, B)
        pending = p.click(B)
        p.listed(p.refresh(), ())
        p.complete(pending, B)
        self.assertEqual((p.rooms, p.playing), ((), None))

    def test_failure_is_not_empty(self):
        p = self.page
        p.listed(p.refresh(), outcome="unavailable")
        self.assertEqual((p.rooms, p.notice), ((A, B), "unavailable"))
        self.assertIsNone(p.click(A))
        p.listed(p.refresh(), ())
        self.assertEqual((p.rooms, p.notice), ((), None))

    def test_mobile_preferences(self):
        for prefs, present, absent in [((0, 0), "", ""), ((0, 1), "P", ""),
                                       ((1, 0), "T", "T"), ((1, 1), "TP", "T")]:
            for configured, expected in [(True, present), (False, absent)]:
                for current in "TP":
                    with self.subTest(prefs=prefs, configured=configured, current=current):
                        tabs, selected = mobile_tabs(prefs, configured, current)
                        self.assertEqual(tabs, expected)
                        self.assertEqual(selected, current if current in expected else expected or "home")


if __name__ == "__main__":
    unittest.main()
