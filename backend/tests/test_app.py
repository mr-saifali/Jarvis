import os
import tempfile
import unittest

from fastapi.testclient import TestClient


class BrowserBackendTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        os.environ["JARVIS_BROWSER_DB"] = os.path.join(self.tmp.name, "browser.db")
        # Import after DB_PATH is set so the test never touches /tmp/jarvis_browser.db.
        import importlib
        import app as backend

        importlib.reload(backend)
        self.backend = backend
        self.client = TestClient(backend.app)

    def tearDown(self):
        self.tmp.cleanup()

    def test_health_and_resolve(self):
        self.assertEqual(self.client.get("/health").status_code, 200)
        cases = [
            ("example.com/path", "https://example.com/path", "domain"),
            ("http://example.com", "https://example.com", "http_upgraded"),
            ("browser me YouTube kholo", "https://www.youtube.com", "known_site"),
            ("youtube pe cricket", "https://www.youtube.com/results?search_query=cricket", "site_search"),
            ("wikipedia pe Einstein", "https://en.wikipedia.org/wiki/Special:Search?search=Einstein", "site_search"),
            ("javascript:alert(1)", "https://www.google.com/search?q=javascript%3Aalert%281%29", "safe_search"),
            ("ncert class 10 science", "https://www.google.com/search?q=ncert%20class%2010%20science", "search"),
        ]
        for query, expected_url, expected_source in cases:
            with self.subTest(query=query):
                res = self.client.post("/api/browser/resolve", json={"query": query})
                self.assertEqual(res.status_code, 200)
                self.assertEqual(res.json()["url"], expected_url)
                self.assertEqual(res.json()["source"], expected_source)

    def test_history_and_bookmarks(self):
        self.assertEqual(self.client.get("/api/browser/history").json(), [])
        posted = self.client.post("/api/browser/history", json={"url": "https://example.com", "title": "Example"})
        self.assertEqual(posted.status_code, 200)
        self.assertEqual(posted.json()[0]["title"], "Example")
        self.assertEqual(len(self.client.get("/api/browser/history").json()), 1)

        rejected = self.client.post("/api/browser/bookmarks", json={"url": "http://insecure.example"})
        self.assertEqual(rejected.status_code, 400)

        self.client.post("/api/browser/bookmarks", json={"url": "https://wikipedia.org", "title": "Wikipedia"})
        self.assertEqual(len(self.client.get("/api/browser/bookmarks").json()), 1)
        removed = self.client.request("DELETE", "/api/browser/bookmarks", json={"url": "https://wikipedia.org"})
        self.assertEqual(removed.json(), [])

        self.client.delete("/api/browser/history")
        self.assertEqual(self.client.get("/api/browser/history").json(), [])


if __name__ == "__main__":
    unittest.main()
