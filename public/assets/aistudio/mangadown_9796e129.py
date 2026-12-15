#!/usr/bin/env python3
"""
MangaGo Playwright Scraper - modern UI edition

Credentials (optional autofill) are read from the environment or typed in the GUI:
    set MANGAGO_EMAIL=you@example.com
    set MANGAGO_PASSWORD=your_password
"""
import os
import re
import logging
import time
import threading
import queue
import zipfile
import ssl
import base64
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from urllib.parse import urljoin, urlparse, urlunparse

from playwright.sync_api import sync_playwright

import tkinter as tk
from tkinter import ttk, scrolledtext, messagebox, filedialog

# -------------------------------------------------------------
# CONSTANTS & CONFIGURATION
# -------------------------------------------------------------
LOGIN_URL = (
    "https://www.mangago.me/home/accounts/login/"
    "?redir=https%3A%2F%2Fwww.mangago.me%2Fhome%2Fnotification%2F"
)
BASE_URL = "https://www.mangago.me"
DEFAULT_EMAIL = "krishnatejhere@gmail.com"
DEFAULT_PASSWORD = "kiTTu@28"
MAX_WORKERS = 8          # parallel image downloads per chapter
DEFAULT_OUTPUT_DIR = r"C:\Users\krish\Kittu\Comica\manhwa"

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)

# The old Selenium script used verify=False / --ignore-certificate-errors, so image hosts
# with bad certificates must keep working here too.
SSL_CTX = ssl.create_default_context()
SSL_CTX.check_hostname = False
SSL_CTX.verify_mode = ssl.CERT_NONE

# Theme colors
BG = "#16171f"
CARD = "#21222e"
CARD_BORDER = "#2e3041"
TEXT = "#e8e8f0"
MUTED = "#9396ab"
ACCENT = "#7c5cff"
ACCENT_HOVER = "#9179ff"
GREEN = "#2ecc71"
GREEN_HOVER = "#4be08a"
CYAN = "#22d3ee"
CYAN_HOVER = "#67e8f9"
PINK = "#ff6bb5"
TEAL = "#14b8a6"
TEAL_HOVER = "#2dd4bf"
YELLOW = "#fbbf24"
ORANGE = "#f5a524"
ORANGE_HOVER = "#ffbb4d"
RED = "#e5484d"
RED_HOVER = "#f06a6e"
DISABLED_BG = "#34364a"
DISABLED_FG = "#6b6e85"

logging.basicConfig(level=logging.INFO, format="%(asctime)s - %(levelname)s - %(message)s")
logger = logging.getLogger("MangaScraperGUI")


def sanitize_filename(name):
    if not name:
        return "Unknown"
    for c in '<>:"/\\|?*':
        name = name.replace(c, "_")
    return name.strip() or "Unknown"


def chapter_key(url):
    """Stable id for a chapter, ignoring the page-number part of the URL.
    .../nhs_v-1-chapter-1202428/1/     -> nhs_v-1-chapter-1202428
    .../nhs_v-1-chapter-1209462/pg-1/  -> nhs_v-1-chapter-1209462
    """
    parts = [p for p in urlparse(url).path.split("/") if p]
    if parts and re.fullmatch(r"(pg-)?\d+", parts[-1], re.IGNORECASE):
        parts = parts[:-1]
    return parts[-1] if parts else url


def build_page_url(url, idx):
    """Swap the trailing page number of a reader URL: .../1/ -> .../7/ and .../pg-1/ -> .../pg-7/"""
    parsed = urlparse(url)
    parts = parsed.path.split("/")
    for j in range(len(parts) - 1, -1, -1):
        if parts[j]:
            m = re.fullmatch(r"(pg-)?(\d+)", parts[j], re.IGNORECASE)
            if not m:
                return None
            parts[j] = f"{m.group(1) or ''}{idx}"
            return urlunparse(parsed._replace(path="/".join(parts)))
    return None


# -------------------------------------------------------------
# JS SNIPPETS
# -------------------------------------------------------------
JS_IMAGE_INFO = r"""
() => {
    const imgs = Array.from(document.querySelectorAll('#pic_container img'));
    const bad = /ajax-loader|blank\.gif|spacer\.|^data:image\/gif|loading\./i;
    const urls = [];
    let placeholders = 0;
    for (const i of imgs) {
        const cands = [
            i.getAttribute('src'), i.getAttribute('data-src'), i.getAttribute('data-original'),
            i.getAttribute('data-lazy-src'), i.getAttribute('data-cfsrc'), i.currentSrc
        ];
        const good = cands.find(c => c && !bad.test(c));
        if (good) urls.push(good); else placeholders++;
    }
    return { urls: urls, placeholders: placeholders, total: imgs.length };
}
"""

# Cycles through every unloaded image in #pic_container so it never gets stuck on one placeholder.
JS_NUDGE = r"""
(step) => {
    const imgs = Array.from(document.querySelectorAll('#pic_container img'));
    const bad = /ajax-loader|blank\.gif|spacer\.|^data:image\/gif|loading\./i;
    const isReal = i => [
        i.getAttribute('src'), i.getAttribute('data-src'), i.getAttribute('data-original'),
        i.getAttribute('data-lazy-src'), i.getAttribute('data-cfsrc'), i.currentSrc
    ].some(c => c && !bad.test(c));
    const unloaded = imgs.filter(i => !isReal(i));
    const idx = Number.isFinite(step) ? step : 0;
    if (unloaded.length > 0) {
        unloaded[idx % unloaded.length].scrollIntoView({ block: 'center' });
    } else if (imgs.length > 0) {
        imgs[idx % imgs.length].scrollIntoView({ block: 'center' });
    }
    window.dispatchEvent(new Event('scroll'));
    window.dispatchEvent(new Event('resize'));
    return imgs.length;
}
"""

JS_SWEEP_TO = r"""
(frac) => {
    const h = Math.max(document.body.scrollHeight, document.documentElement.scrollHeight);
    window.scrollTo(0, Math.floor(h * frac));
    window.dispatchEvent(new Event('scroll'));
}
"""

JS_FETCH_B64 = """
async (url) => {
    const r = await fetch(url, { credentials: 'include' });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const buf = new Uint8Array(await r.arrayBuffer());
    let bin = '';
    const chunk = 0x8000;
    for (let i = 0; i < buf.length; i += chunk) {
        bin += String.fromCharCode.apply(null, buf.subarray(i, i + chunk));
    }
    return btoa(bin);
}
"""


# -------------------------------------------------------------
# THREAD-SAFE PLAYWRIGHT SCRAPER CLASS
# -------------------------------------------------------------
class MangaScraper:
    def __init__(self, gui_queue, pause_event, stop_scrape_event):
        self.gui_queue = gui_queue
        self.pause_event = pause_event            # set = running, clear = paused
        self.stop_scrape_event = stop_scrape_event
        self.shutdown_event = threading.Event()


        self.playwright = None
        self.browser = None
        self.context = None
        self.page = None

        self.task_queue = queue.Queue()
        threading.Thread(target=self._worker_loop, daemon=True).start()

    # ---------- helpers ----------
    def log(self, level, msg):
        self.gui_queue.put(("log", level, msg))

    def should_stop(self):
        return self.stop_scrape_event.is_set() or self.shutdown_event.is_set()

    def wait_if_paused(self):
        while not self.pause_event.is_set() and not self.should_stop():
            time.sleep(0.3)

    # ---------- worker thread ----------
    def _worker_loop(self):
        """All Playwright calls happen on this single dedicated thread."""
        try:
            self.playwright = sync_playwright().start()
            self.browser = self.playwright.chromium.launch(
                headless=False,
                channel="chrome",
                args=[
                    "--disable-blink-features=AutomationControlled",
                    "--no-sandbox",
                    "--disable-dev-shm-usage",
                    "--ignore-certificate-errors",
                ],
            )
            self.context = self.browser.new_context(
                viewport={"width": 1280, "height": 800},
                user_agent=USER_AGENT,
                ignore_https_errors=True,
            )
            self.page = self.context.new_page()
        except Exception as e:
            self.log("error", f"Failed to start browser (is Google Chrome installed?): {e}")
            self.gui_queue.put(("browser_failed",))
            return

        while not self.shutdown_event.is_set():
            try:
                task = self.task_queue.get(timeout=0.5)
            except queue.Empty:
                continue

            kind = task[0]
            if kind == "open_browser":
                self._action_open_browser(task[1], task[2])
            elif kind == "start_scrape":
                self._action_start_scrape(task[1])
            elif kind == "exit":
                break

        try:
            if self.browser:
                self.browser.close()
            if self.playwright:
                self.playwright.stop()
        except Exception:
            pass

    # ---------- public API (called from GUI thread) ----------
    def open_browser(self, email, password):
        self.task_queue.put(("open_browser", email, password))

    def run_scraper_loop(self, output_dir):
        self.task_queue.put(("start_scrape", output_dir))

    def close(self):
        self.stop_scrape_event.set()
        self.shutdown_event.set()
        self.task_queue.put(("exit",))

    # ---------- actions ----------
    def _action_open_browser(self, email, password):
        try:
            self.log("info", "Opening login page...")
            self.page.goto(LOGIN_URL, wait_until="domcontentloaded", timeout=60000)
            self.page.bring_to_front()
            self._wait_for_cloudflare()

            if email and password:
                try:
                    self.page.wait_for_selector("#email", timeout=15000)
                    self.page.fill("#email", email)
                    self.page.fill("#password", password)
                    self.log("warning", "Credentials autofilled. Complete the CAPTCHA manually.")
                except Exception as e:
                    self.log("error", f"Could not autofill login fields: {e}")
            else:
                self.log("info", "No credentials provided - log in manually in the browser.")

            self.gui_queue.put(("browser_ready",))
            self.gui_queue.put((
                "dialog", "Browser Ready",
                "1. Complete Login/CAPTCHA in the browser\n"
                "2. Navigate to your target chapter 1\n"
                "3. Return here and click 'Start Scraping'",
            ))
        except Exception as e:
            self.log("error", f"Failed to open browser page: {e}")
            self.gui_queue.put(("browser_failed",))

    def _wait_for_cloudflare(self, max_wait=90):
        """If a Cloudflare 'checking your browser' page shows up, wait for it to clear."""
        start = time.time()
        warned = False
        while time.time() - start < max_wait and not self.should_stop():
            try:
                title = (self.page.title() or "").lower()
            except Exception:
                title = ""
            if "just a moment" in title or "attention required" in title:
                if not warned:
                    self.log("warning", "Cloudflare check detected - waiting for it to clear...")
                    warned = True
                time.sleep(1)
            else:
                return

    # ---------- page loading ----------
    def _read_image_info(self):
        try:
            return self.page.evaluate(JS_IMAGE_INFO)
        except Exception:
            return {"urls": [], "placeholders": 0, "total": 0}

    def _read_page_meta(self):
        try:
            names = self.page.evaluate(
                """() => ({
                    series: (document.querySelector('#series') || {}).textContent || '',
                    chapter: (document.querySelector('#dropdown-chapter-page') || {}).textContent || ''
                })"""
            )
        except Exception:
            names = {"series": "", "chapter": ""}
        series = sanitize_filename(names["series"].strip()) if names["series"].strip() else "Unknown_Series"
        chapter = sanitize_filename(names["chapter"].strip()) if names["chapter"].strip() else "Unknown_Chapter"
        return series, chapter

    def _sweep_page_once(self):
        for frac in (0.0, 0.12, 0.25, 0.38, 0.50, 0.62, 0.75, 0.88, 1.0):
            if self.should_stop():
                return
            self.wait_if_paused()
            try:
                self.page.evaluate(JS_SWEEP_TO, frac)
            except Exception:
                pass
            time.sleep(0.25)

    def wait_for_page_ready(self):
        """Return only when every image of this page has a real URL (sweeps + reloads if incomplete)."""
        max_reloads = 2
        stall_limit = 45

        for reload_idx in range(max_reloads + 1):
            try:
                self.page.wait_for_load_state("domcontentloaded", timeout=45000)
            except Exception:
                self.log("warning", "DOM content load timed out - continuing anyway.")

            self._wait_for_cloudflare()

            try:
                self.page.wait_for_selector("#pic_container img", state="attached", timeout=25000)
            except Exception:
                self.log("warning", "Timed out waiting for images inside #pic_container.")
                if reload_idx < max_reloads and not self.should_stop():
                    self.log("warning", "Reloading page to retry loading images...")
                    try:
                        self.page.reload(wait_until="domcontentloaded", timeout=45000)
                    except Exception:
                        pass
                    continue
                return False

            _cur, expected = self.parse_tip(self.read_page_tip_text())
            info = self._read_image_info()
            target = expected if (expected and info["total"] > 1) else None

            if target and target > 1:
                self.gui_queue.put(("status", f"Scrolling chapter to trigger all {target} pages..."))
                self._sweep_page_once()

            def is_done(i):
                if not i["urls"]:
                    return False
                if target is not None:
                    return len(i["urls"]) >= target
                return i["placeholders"] == 0

            last_count, last_change = -1, time.time()
            step = 0
            stalled = False
            while not self.should_stop():
                self.wait_if_paused()
                info = self._read_image_info()
                if is_done(info):
                    time.sleep(0.4)
                    again = self._read_image_info()
                    if is_done(again) and len(again["urls"]) == len(info["urls"]):
                        info = again
                        break
                    info = again

                cur_count = len(info["urls"])
                if cur_count != last_count:
                    last_count, last_change = cur_count, time.time()
                elif time.time() - last_change > stall_limit:
                    stalled = True
                    break

                self.gui_queue.put(("status", f"Waiting for all pages: {cur_count}/{target or info['total']}..."))
                try:
                    self.page.evaluate(JS_NUDGE, step)
                except Exception:
                    pass
                step += 1
                time.sleep(0.45)

            if not stalled or self.should_stop():
                break

            missing_cnt = (target - len(info["urls"])) if target else info["placeholders"]
            if reload_idx < max_reloads and missing_cnt > 0:
                self.log("warning", f"Page stalled at {len(info['urls'])}/{target or info['total']} - reloading to recover remaining pages ({reload_idx + 1}/{max_reloads})...")
                try:
                    self.page.reload(wait_until="domcontentloaded", timeout=45000)
                    time.sleep(1.5)
                except Exception:
                    pass
                continue
            else:
                self.log("warning", f"Image list stalled at {len(info['urls'])}/{target or info['total']} - continuing with what is available.")
                break

        try:
            self.page.evaluate("window.scrollTo(0, 0)")
        except Exception:
            pass

        if target and len(info["urls"]) < target:
            self.log("warning", f"Only {len(info['urls'])} of {target} images found on this page.")
        elif not target and info["placeholders"]:
            self.log("warning", f"{info['placeholders']} image(s) still show placeholders.")
        return True

    def load_page_logic(self):
        ready = self.wait_for_page_ready()
        series, chapter = self._read_page_meta()

        img_urls = []
        if ready:
            info = self._read_image_info()
            for src in info["urls"]:
                url = src if src.lower().startswith(("data:", "blob:")) else urljoin(self.page.url, src)
                img_urls.append(url)
            self.log("info", f"Detected {len(img_urls)} image(s) on the page.")

        return img_urls, chapter, series

    # ---------- downloading (parallel) ----------
    @staticmethod
    def _sniff_ext(data, url):
        if data[:3] == b"\xff\xd8\xff":
            return "jpg"
        if data[:8] == b"\x89PNG\r\n\x1a\n":
            return "png"
        if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
            return "webp"
        if data[:4] == b"GIF8":
            return "gif"
        ext = os.path.splitext(urlparse(url).path)[1].lstrip(".").lower()
        return ext if ext in ("jpg", "jpeg", "png", "webp", "gif", "avif") else "jpg"

    def _build_headers(self, urls):
        """Cookie/UA/Referer headers per host, built on the Playwright thread."""
        referer = self.page.url
        by_host = {}
        for u in urls:
            if u.lower().startswith(("data:", "blob:")):
                continue
            host = urlparse(u).netloc
            if host in by_host:
                continue
            try:
                cookies = self.context.cookies(u)
                cookie_header = "; ".join(f"{c['name']}={c['value']}" for c in cookies)
            except Exception:
                cookie_header = ""
            h = {
                "User-Agent": USER_AGENT,
                "Referer": referer,
                "Accept": "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
            }
            if cookie_header:
                h["Cookie"] = cookie_header
            by_host[host] = h
        return by_host

    @staticmethod
    def _is_image(data):
        """Reject Cloudflare/HTML error pages and empty bodies that would otherwise be saved as 'images'."""
        if not data or len(data) < 64:
            return False
        if (data[:3] == b"\xff\xd8\xff" or data[:8] == b"\x89PNG\r\n\x1a\n" or data[:4] == b"GIF8"
                or (data[:4] == b"RIFF" and data[8:12] == b"WEBP") or data[4:12] in (b"ftypavif", b"ftypavis")
                or data[:2] == b"BM"):
            return True
        head = data[:200].lstrip().lower()
        if head.startswith((b"<", b"{", b"error")):
            return False
        return len(data) > 2000

    def _fetch_bytes(self, url, headers, retries=4):
        """Runs in a pool thread - must NOT touch Playwright."""
        for attempt in range(retries):
            self.wait_if_paused()
            if self.should_stop():
                return None
            try:
                req = urllib.request.Request(url, headers=headers)
                with urllib.request.urlopen(req, timeout=30, context=SSL_CTX) as r:
                    data = r.read()
                    if r.status == 200 and self._is_image(data):
                        return data
            except Exception:
                pass
            time.sleep(0.5 * (attempt + 1))
        return None

    def _fallback_download(self, url):
        """Slow, thorough path on the Playwright thread. Tries three different ways, validating each."""
        if not url.lower().startswith(("data:", "blob:")):
            # 1) fresh cookies/referer via urllib
            try:
                hdrs = self._build_headers([url])[urlparse(url).netloc]
                req = urllib.request.Request(url, headers=hdrs)
                with urllib.request.urlopen(req, timeout=40, context=SSL_CTX) as r:
                    data = r.read()
                    if r.status == 200 and self._is_image(data):
                        return data
            except Exception:
                pass
            # 2) the browser's own network stack
            try:
                r = self.page.request.get(url, headers={"Referer": self.page.url}, timeout=40000)
                if r.status == 200 and self._is_image(r.body()):
                    return r.body()
            except Exception:
                pass
        # 3) fetch from inside the page (blob:/data: and cookie-gated URLs)
        try:
            data = base64.b64decode(self.page.evaluate(JS_FETCH_B64, url))
            if self._is_image(data):
                return data
        except Exception:
            pass
        return None

    # ---------- page counter  e.g. "(3/28)" ----------
    def read_page_tip_text(self):
        try:
            return self.page.evaluate(
                "() => { const e = document.querySelector('.multi_pg_tip'); return e ? e.textContent.trim() : ''; }"
            )
        except Exception:
            return None   # page is mid-navigation

    @staticmethod
    def parse_tip(tip):
        m = re.search(r"\(\s*(\d+)\s*/\s*(\d+)\s*\)", tip or "")
        return (int(m.group(1)), int(m.group(2))) if m else (None, None)

    # ---------- navigation ----------
    def click_next(self, current_url, prev_tip):
        """Click 'next >' and wait until the page really changed (new URL or new page counter).
        Returns True if we moved on, False if there is no next button / nothing changed."""
        locator = self.page.locator("a.next_page, div.next_page a")
        for i in range(locator.count()):
            btn = locator.nth(i)
            href = (btn.get_attribute("href") or "").strip()
            if not href or href.lower().startswith("javascript") or href == "#":
                continue

            try:
                btn.scroll_into_view_if_needed(timeout=5000)
                btn.click(timeout=10000)
            except Exception:
                try:
                    btn.dispatch_event("click")
                except Exception as e:
                    self.log("warning", f"Could not click next button: {e}")
                    continue

            # wait for the URL or the "(n/N)" counter to change
            changed = False
            deadline = time.time() + 25
            while time.time() < deadline and not self.should_stop():
                if self.page.url != current_url:
                    changed = True
                    break
                tip_now = self.read_page_tip_text()
                if prev_tip and tip_now and tip_now != prev_tip:
                    changed = True
                    break
                time.sleep(0.1)

            if not changed:
                self.log("warning", "Clicked next but nothing changed on the page.")
                return False

            try:
                self.page.wait_for_load_state("domcontentloaded", timeout=30000)
            except Exception:
                pass

            # same chapter, new page: make sure the counter has really moved on
            if prev_tip and chapter_key(self.page.url) == chapter_key(current_url):
                end = time.time() + 10
                while time.time() < end and not self.should_stop():
                    tip_now = self.read_page_tip_text()
                    if tip_now and tip_now != prev_tip:
                        break
                    time.sleep(0.1)
            return True
        return False

    # ---------- per-chapter helpers ----------
    def _submit_download(self, executor, url):
        """Start downloading one image in the background right away (None for blob:/data:)."""
        if url.lower().startswith(("data:", "blob:")):
            return None
        headers = self._build_headers([url])[urlparse(url).netloc]
        return executor.submit(self._fetch_bytes, url, headers)

    @staticmethod
    def _cbz_image_count(path):
        try:
            with zipfile.ZipFile(path) as z:
                return len(z.namelist())
        except Exception:
            return 0

    def _flush_chapter(self, pending, output_dir):
        """Collect the background downloads, retry anything missing, then write a single .cbz."""
        ex = pending["executor"]
        urls, name, series = pending["urls"], pending["name"], pending["series"]
        expected = pending["expected"]
        total = len(urls)

        try:
            self.gui_queue.put(("chapter", f"{series}  -  {name}"))

            if pending["skip"]:
                self.log("info", f"Skipped '{name}.cbz' - already complete.")
                self.gui_queue.put(("progress", 1, 1))
                return True
            if not total:
                self.log("error", f"No images collected for {name}.")
                return False

            if expected and total < expected and len(pending["pages_seen"]) < expected:
                missing_pages = sorted(set(range(1, expected + 1)) - pending["pages_seen"])
                self.log("warning", f"{name}: found {total} image URL(s) but the counter says {expected}. "
                                    f"Pages not captured: {missing_pages[:20]}")

            self.log("chapter", f">>> Saving: {series} - {name} ({total} images)")
            self.gui_queue.put(("status", "Finishing downloads..."))

            # round 0: results of the background downloads
            results = {}
            for i, url in enumerate(urls):
                if self.should_stop():
                    return False
                fut = pending["futures"].get(url)
                data = fut.result() if fut else None
                if data and self._is_image(data):
                    results[i] = data
                self.gui_queue.put(("progress", len(results), total))

            # rounds 1-4: every missing image gets slower, more thorough attempts
            for rnd in range(1, 5):
                missing = [i for i in range(total) if i not in results]
                if not missing or self.should_stop():
                    break
                self.log("warning", f"Retry round {rnd}: {len(missing)} image(s) missing "
                                    f"(#{', #'.join(str(i + 1) for i in missing[:12])}"
                                    f"{'...' if len(missing) > 12 else ''})")
                for i in missing:
                    self.wait_if_paused()
                    if self.should_stop():
                        return False
                    data = self._fallback_download(urls[i])
                    if data:
                        results[i] = data
                        self.gui_queue.put(("progress", len(results), total))
                        self.gui_queue.put(("status", f"Recovered image {i + 1} ({len(results)}/{total})"))
                time.sleep(0.8 * rnd)

            failed = [i + 1 for i in range(total) if i not in results]
            for n in failed:
                self.log("error", f"Image #{n} could not be downloaded: {urls[n - 1][:110]}")

            if not results:
                self.log("error", f"Nothing could be downloaded for {name}.")
                return False

            series_dir = os.path.join(output_dir, series)
            os.makedirs(series_dir, exist_ok=True)
            cbz_path = os.path.join(series_dir, f"{name}.cbz")
            tmp_path = cbz_path + ".part"
            with zipfile.ZipFile(tmp_path, "w", compression=zipfile.ZIP_STORED) as zipf:
                for i in sorted(results):
                    ext = self._sniff_ext(results[i], urls[i])
                    zipf.writestr(f"{i + 1:03d}.{ext}", results[i])
            os.replace(tmp_path, cbz_path)

            want = max(expected or 0, total)
            if len(results) >= want:
                self.log("success", f"Saved {name}.cbz - COMPLETE ({len(results)}/{want} pages)")
            else:
                self.log("warning", f"Saved {name}.cbz - INCOMPLETE ({len(results)}/{want} pages). "
                                    f"Run again to retry; incomplete files are re-downloaded automatically.")
            return True
        finally:
            ex.shutdown(wait=False, cancel_futures=True)

    # ---------- main scrape loop ----------
    def _action_start_scrape(self, output_dir):
        if not self.page:
            self.log("error", "Browser is not open! Click 'Open Browser & Login' first.")
            self.gui_queue.put(("done", "Error: browser not open"))
            return

        output_dir = os.path.abspath(output_dir or DEFAULT_OUTPUT_DIR)
        chapters_done = 0
        pending = None

        try:
            while not self.should_stop():
                current_url = self.page.url
                key = chapter_key(current_url)

                self.wait_if_paused()
                if self.should_stop():
                    break

                # new chapter reached -> write out the previous one before loading the new chapter
                if pending and pending["key"] != key:
                    if self._flush_chapter(pending, output_dir):
                        chapters_done += 1
                        self.gui_queue.put(("stats", chapters_done))
                    pending = None
                    if self.should_stop():
                        break

                # ---- fast lane: chapter already saved completely -> just click through ----
                if pending and pending["skip"] and pending["key"] == key:
                    try:
                        self.page.wait_for_load_state("domcontentloaded", timeout=30000)
                    except Exception:
                        pass
                    tip = self.read_page_tip_text()
                    cur, total = self.parse_tip(tip)
                    self.gui_queue.put(("status", f"Skipping finished chapter... page {cur}/{total}"))
                    if cur and total:
                        self.gui_queue.put(("progress", cur, total))
                    if not self.click_next(current_url, tip):
                        self.log("info", "No more 'next' button found. Finished.")
                        break
                    continue

                try:
                    self.page.wait_for_load_state("domcontentloaded", timeout=30000)
                except Exception:
                    pass
                self._wait_for_cloudflare()

                tip = self.read_page_tip_text()
                cur, total = self.parse_tip(tip)
                series, chapter = self._read_page_meta()

                if pending is None:
                    name = sanitize_filename(key if chapter.startswith("Unknown") else chapter)
                    pending = {
                        "key": key, "name": name, "series": series,
                        "expected": total, "urls": [], "seen": set(), "pages_seen": set(),
                        "futures": {}, "skip": False,
                        "executor": ThreadPoolExecutor(max_workers=MAX_WORKERS),
                    }
                    cbz_path = os.path.join(output_dir, series, f"{name}.cbz")
                    if os.path.exists(cbz_path):
                        have = self._cbz_image_count(cbz_path)
                        if total and have >= total:
                            pending["skip"] = True
                            self.log("info", f"'{name}.cbz' already has {have}/{total} pages - skipping.")
                        else:
                            self.log("warning", f"'{name}.cbz' exists but looks incomplete "
                                                f"({have}/{total or '?'}) - downloading again.")
                    self.gui_queue.put(("chapter", f"{series}  -  {name}"))
                    if pending["skip"]:
                        self.gui_queue.put(("status", "Skipping finished chapter..."))
                        if not self.click_next(current_url, tip):
                            break
                        continue

                # ---- normal lane: load page (retry if it came up empty) ----
                self.gui_queue.put(("status", "Waiting for all pages to load..."))
                img_urls = []
                for attempt in range(3):
                    img_urls, chapter, series = self.load_page_logic()
                    if img_urls or self.should_stop():
                        break
                    if attempt < 2:
                        self.log("warning", "No images found - reloading the page...")
                        try:
                            self.page.reload(wait_until="domcontentloaded", timeout=45000)
                        except Exception:
                            pass

                if self.should_stop():
                    break

                tip = self.read_page_tip_text()
                cur, total = self.parse_tip(tip)
                if total and not pending["expected"]:
                    pending["expected"] = total

                # ---- collect this page's image(s) ----
                already_have_page = bool(cur) and cur in pending["pages_seen"]
                new_urls = [] if already_have_page else [u for u in img_urls if u not in pending["seen"]]

                # counter says it's a new page but we only see old images -> DOM not updated yet
                if not new_urls and cur and not already_have_page:
                    for _ in range(12):
                        time.sleep(0.5)
                        info = self._read_image_info()
                        fresh = [urljoin(self.page.url, u) for u in info["urls"]]
                        new_urls = [u for u in fresh if u not in pending["seen"]]
                        if new_urls:
                            break

                if total and len(img_urls) > 1 and len(img_urls) >= total:
                    pending["pages_seen"].update(range(1, total + 1))   # whole chapter was on this page
                if cur:
                    if new_urls:
                        pending["pages_seen"].add(cur)
                    else:
                        self.log("error", f"Page {cur}/{total}: no new image found - it will be missing.")

                for u in new_urls:
                    pending["seen"].add(u)
                    pending["urls"].append(u)
                    pending["futures"][u] = self._submit_download(pending["executor"], u)

                if cur and total:
                    self.gui_queue.put(("progress", cur, total))
                self.gui_queue.put(("status", f"Page {cur or '?'}/{total or '?'} captured - "
                                              f"{len(pending['urls'])} image(s) downloading"))
                self.log("info", f"{pending['name']}: page {cur or '?'}/{total or '?'} "
                                 f"(+{len(new_urls)} image(s))")

                # ---- next page / chapter ----
                try:
                    if not self.click_next(current_url, tip):
                        self.log("info", "No more 'next' button found. Finished.")
                        break
                except Exception as e:
                    self.log("error", f"Navigation error: {e}")
                    break

            # write the last chapter
            if pending and not self.should_stop():
                if self._flush_chapter(pending, output_dir):
                    chapters_done += 1
                    self.gui_queue.put(("stats", chapters_done))
                pending = None

        except Exception as e:
            self.log("error", f"Critical processing error: {e}")
        finally:
            if pending:
                pending["executor"].shutdown(wait=False, cancel_futures=True)
            stopped = self.should_stop()
            msg = (
                f"Stopped. {chapters_done} chapter(s) processed."
                if stopped
                else f"Finished. {chapters_done} chapter(s) processed. Ready for next series."
            )
            self.gui_queue.put(("done", msg))


# -------------------------------------------------------------
# ROUNDED BUTTON WIDGET
# -------------------------------------------------------------
class RoundedButton(tk.Canvas):
    def __init__(self, parent, text, command=None, bg_color=ACCENT, hover_color=ACCENT_HOVER,
                 fg_color="#ffffff", radius=14, height=42, font=("Segoe UI", 10, "bold"),
                 parent_bg=BG, **kw):
        super().__init__(parent, height=height, bg=parent_bg, highlightthickness=0, bd=0, **kw)
        self._text = text
        self._command = command
        self._bg = bg_color
        self._hover = hover_color
        self._fg = fg_color
        self._radius = radius
        self._font = font
        self._enabled = True
        self._hovering = False
        self._pressed = False

        self.bind("<Configure>", lambda e: self._draw())
        self.bind("<Enter>", self._on_enter)
        self.bind("<Leave>", self._on_leave)
        self.bind("<ButtonPress-1>", self._on_press)
        self.bind("<ButtonRelease-1>", self._on_release)

    def _rounded_rect(self, x1, y1, x2, y2, r, **kw):
        pts = [
            x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r,
            x2, y2 - r, x2, y2, x2 - r, y2, x1 + r, y2,
            x1, y2, x1, y2 - r, x1, y1 + r, x1, y1,
        ]
        return self.create_polygon(pts, smooth=True, **kw)

    def _draw(self):
        self.delete("all")
        w, h = self.winfo_width(), self.winfo_height()
        if w < 4 or h < 4:
            return
        if not self._enabled:
            fill, fg = DISABLED_BG, DISABLED_FG
        elif self._pressed:
            fill, fg = self._hover, self._fg
        elif self._hovering:
            fill, fg = self._hover, self._fg
        else:
            fill, fg = self._bg, self._fg
        r = min(self._radius, h // 2, w // 2)
        self._rounded_rect(1, 1, w - 1, h - 1, r, fill=fill, outline=fill)
        self.create_text(w // 2, h // 2, text=self._text, fill=fg, font=self._font)

    def _on_enter(self, _):
        self._hovering = True
        if self._enabled:
            self.config(cursor="hand2")
        self._draw()

    def _on_leave(self, _):
        self._hovering = False
        self._pressed = False
        self.config(cursor="")
        self._draw()

    def _on_press(self, _):
        if self._enabled:
            self._pressed = True
            self._draw()

    def _on_release(self, e):
        was_pressed = self._pressed
        self._pressed = False
        self._draw()
        if self._enabled and was_pressed and 0 <= e.x <= self.winfo_width() and 0 <= e.y <= self.winfo_height():
            if self._command:
                self._command()

    # --- public ---
    def set_enabled(self, enabled):
        self._enabled = enabled
        self._draw()

    def set_text(self, text):
        self._text = text
        self._draw()

    def set_colors(self, bg_color, hover_color):
        self._bg, self._hover = bg_color, hover_color
        self._draw()


# -------------------------------------------------------------
# MAIN GUI
# -------------------------------------------------------------
class ScraperGUI(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("MangaGo Playwright Pro Scraper")
        self.geometry("780x780")
        self.minsize(640, 640)
        self.configure(bg=BG)

        self.gui_queue = queue.Queue()
        self.pause_event = threading.Event()
        self.pause_event.set()
        self.stop_scrape_event = threading.Event()
        self.running = False

        self.output_var = tk.StringVar(value=DEFAULT_OUTPUT_DIR)
        self.email_var = tk.StringVar(value=os.environ.get("MANGAGO_EMAIL", DEFAULT_EMAIL))
        self.password_var = tk.StringVar(value=os.environ.get("MANGAGO_PASSWORD", DEFAULT_PASSWORD))

        self.scraper = MangaScraper(self.gui_queue, self.pause_event, self.stop_scrape_event)

        self._setup_style()
        self._build_ui()
        self.protocol("WM_DELETE_WINDOW", self.destroy)
        self.after(150, self._process_queue)

    # ---------- styling ----------
    def _setup_style(self):
        style = ttk.Style(self)
        if "clam" in style.theme_names():
            style.theme_use("clam")
        style.configure(
            "Accent.Horizontal.TProgressbar",
            troughcolor="#12131a", background=CYAN,
            bordercolor=CARD, lightcolor=CYAN, darkcolor=ACCENT, thickness=18,
        )
        style.configure(
            "Done.Horizontal.TProgressbar",
            troughcolor="#12131a", background=GREEN,
            bordercolor=CARD, lightcolor=GREEN_HOVER, darkcolor=TEAL, thickness=18,
        )
        style.configure(
            "Dark.Vertical.TScrollbar",
            background=CARD_BORDER, troughcolor=CARD, bordercolor=CARD,
            arrowcolor=MUTED, relief="flat",
        )

    def _card(self, parent, title, accent=ACCENT):
        outer = tk.Frame(parent, bg=CARD, highlightthickness=1, highlightbackground=CARD_BORDER)
        tk.Frame(outer, bg=accent, height=3).pack(fill="x")
        tk.Label(outer, text="●  " + title, bg=CARD, fg=accent, font=("Segoe UI", 9, "bold")).pack(
            anchor="w", padx=14, pady=(8, 0))
        inner = tk.Frame(outer, bg=CARD)
        inner.pack(fill="both", expand=True, padx=14, pady=(4, 12))
        return outer, inner

    def _entry(self, parent, var, show=None):
        return tk.Entry(
            parent, textvariable=var, show=show, bg=BG, fg=TEXT, insertbackground=TEXT,
            relief="flat", font=("Segoe UI", 10), highlightthickness=1,
            highlightbackground=CARD_BORDER, highlightcolor=ACCENT,
        )

    # ---------- layout ----------
    def _build_ui(self):
        header = tk.Frame(self, bg=BG)
        header.pack(fill="x", padx=20, pady=(18, 6))
        title_row = tk.Frame(header, bg=BG)
        title_row.pack(anchor="w")
        tk.Label(title_row, text="MangaGo", bg=BG, fg=PINK,
                 font=("Segoe UI", 22, "bold")).pack(side="left")
        tk.Label(title_row, text=" Scraper", bg=BG, fg=CYAN,
                 font=("Segoe UI", 22, "bold")).pack(side="left")
        tk.Label(header, text="Downloads chapters to .cbz and follows the 'next' button automatically",
                 bg=BG, fg=MUTED, font=("Segoe UI", 9)).pack(anchor="w")
        stripe = tk.Frame(header, bg=BG)
        stripe.pack(fill="x", pady=(8, 0))
        for i, col in enumerate((ACCENT, PINK, CYAN, GREEN)):
            stripe.columnconfigure(i, weight=1, uniform="s")
            tk.Frame(stripe, bg=col, height=3).grid(row=0, column=i, sticky="ew")

        # --- configuration ---
        cfg_outer, cfg = self._card(self, "CONFIGURATION", ACCENT)
        cfg_outer.pack(fill="x", padx=20, pady=6)
        cfg.columnconfigure(1, weight=1)

        tk.Label(cfg, text="Output folder", bg=CARD, fg=TEXT, font=("Segoe UI", 9)).grid(
            row=0, column=0, sticky="w", pady=4, padx=(0, 10))
        self._entry(cfg, self.output_var).grid(row=0, column=1, sticky="ew", ipady=5, pady=4)
        RoundedButton(cfg, "Browse", command=self.browse_output, bg_color=TEAL,
                      hover_color=TEAL_HOVER, fg_color="#04201c", height=32, radius=10, width=80,
                      font=("Segoe UI", 9, "bold"), parent_bg=CARD).grid(
            row=0, column=2, padx=(8, 0), pady=4)

        tk.Label(cfg, text="Email", bg=CARD, fg=TEXT, font=("Segoe UI", 9)).grid(
            row=1, column=0, sticky="w", pady=4, padx=(0, 10))
        self._entry(cfg, self.email_var).grid(row=1, column=1, columnspan=2, sticky="ew", ipady=5, pady=4)

        tk.Label(cfg, text="Password", bg=CARD, fg=TEXT, font=("Segoe UI", 9)).grid(
            row=2, column=0, sticky="w", pady=4, padx=(0, 10))
        self._entry(cfg, self.password_var, show="•").grid(
            row=2, column=1, columnspan=2, sticky="ew", ipady=5, pady=4)

        # --- progress ---
        prog_outer, prog = self._card(self, "PROGRESS", CYAN)
        prog_outer.pack(fill="x", padx=20, pady=6)

        self.lbl_chapter = tk.Label(prog, text="Idle", bg=CARD, fg=PINK,
                                    font=("Segoe UI", 11, "bold"), anchor="w")
        self.lbl_chapter.pack(fill="x")

        self.progress = ttk.Progressbar(prog, style="Accent.Horizontal.TProgressbar",
                                        orient="horizontal", mode="determinate", maximum=100)
        self.progress.pack(fill="x", pady=(8, 4))

        row = tk.Frame(prog, bg=CARD)
        row.pack(fill="x")
        self.lbl_status = tk.Label(row, text="Waiting to start", bg=CARD, fg=MUTED,
                                   font=("Segoe UI", 9), anchor="w")
        self.lbl_status.pack(side="left")
        self.lbl_percent = tk.Label(row, text="0%", bg=CARD, fg=CYAN, font=("Segoe UI", 11, "bold"))
        self.lbl_percent.pack(side="right")
        self.lbl_stats = tk.Label(row, text="Chapters done: 0", bg=CARD, fg=YELLOW, font=("Segoe UI", 9, "bold"))
        self.lbl_stats.pack(side="right", padx=14)

        # --- buttons ---
        btns = tk.Frame(self, bg=BG)
        btns.pack(fill="x", padx=20, pady=(10, 4))
        for c in range(3):
            btns.columnconfigure(c, weight=1, uniform="b")

        self.btn_browser = RoundedButton(btns, "1. Open Browser & Login", command=self.launch_browser,
                                         bg_color=ACCENT, hover_color=ACCENT_HOVER)
        self.btn_browser.grid(row=0, column=0, sticky="ew", padx=(0, 6), pady=4)

        self.btn_start = RoundedButton(btns, "2. Start Scraping", command=self.start_scrape,
                                       bg_color=GREEN, hover_color=GREEN_HOVER, fg_color="#0b1a10")
        self.btn_start.grid(row=0, column=1, sticky="ew", padx=6, pady=4)
        self.btn_start.set_enabled(False)

        self.btn_stop = RoundedButton(btns, "Stop", command=self.stop_scrape,
                                      bg_color=RED, hover_color=RED_HOVER)
        self.btn_stop.grid(row=0, column=2, sticky="ew", padx=(6, 0), pady=4)
        self.btn_stop.set_enabled(False)

        self.btn_pause = RoundedButton(btns, "Pause", command=self.toggle_pause,
                                       bg_color=ORANGE, hover_color=ORANGE_HOVER, fg_color="#241700")
        self.btn_pause.grid(row=1, column=0, columnspan=3, sticky="ew", pady=4)
        self.btn_pause.set_enabled(False)

        # --- logs ---
        log_outer, log_inner = self._card(self, "LIVE ACTIVITY LOG", GREEN)
        log_outer.pack(fill="both", expand=True, padx=20, pady=(6, 18))

        self.log_box = scrolledtext.ScrolledText(
            log_inner, wrap="word", font=("Consolas", 9), bg="#12131a", fg="#d4d4d4",
            relief="flat", borderwidth=0, highlightthickness=0, insertbackground="#d4d4d4",
            padx=8, pady=8,
        )
        self.log_box.pack(fill="both", expand=True)
        self.log_box.tag_config("info", foreground="#cfd2e6")
        self.log_box.tag_config("warning", foreground="#f5c451")
        self.log_box.tag_config("error", foreground="#ff6b70")
        self.log_box.tag_config("success", foreground="#4be08a")
        self.log_box.tag_config("chapter", foreground="#a897ff", font=("Consolas", 9, "bold"))
        self.log_box.tag_config("system", foreground="#6fb7ff")
        self.log_box.configure(state="disabled")

    # ---------- helpers ----------
    def _append_log(self, level, msg):
        tag = level if level in ("info", "warning", "error", "success", "chapter", "system") else "info"
        stamp = time.strftime("%H:%M:%S")
        self.log_box.configure(state="normal")
        self.log_box.insert("end", f"[{stamp}] [{level.upper()}] {msg}\n", tag)
        self.log_box.see("end")
        self.log_box.configure(state="disabled")

    def _set_running(self, running):
        self.running = running
        self.btn_start.set_enabled(not running)
        self.btn_stop.set_enabled(running)
        self.btn_pause.set_enabled(running)
        if not running:
            self.pause_event.set()
            self.btn_pause.set_text("Pause")

    # ---------- button handlers ----------
    def browse_output(self):
        folder = filedialog.askdirectory(initialdir=self.output_var.get() or os.getcwd())
        if folder:
            self.output_var.set(os.path.normpath(folder))

    def launch_browser(self):
        self.btn_browser.set_enabled(False)
        self.btn_browser.set_text("Opening browser...")
        self.scraper.open_browser(self.email_var.get().strip(), self.password_var.get())

    def start_scrape(self):
        if self.running:
            return
        self.stop_scrape_event.clear()
        self.pause_event.set()
        self._set_running(True)
        self.progress["value"] = 0
        self.progress.configure(style="Accent.Horizontal.TProgressbar")
        self.lbl_percent.config(text="0%", fg=CYAN)
        self.lbl_stats.config(text="Chapters done: 0")
        self._append_log("system", "Scraping started.")
        self.scraper.run_scraper_loop(self.output_var.get().strip() or DEFAULT_OUTPUT_DIR)

    def stop_scrape(self):
        if not self.running:
            return
        self.stop_scrape_event.set()
        self.pause_event.set()  # release any pause wait so the loop can exit
        self.lbl_status.config(text="Stopping...")
        self._append_log("system", "Stop requested...")

    def toggle_pause(self):
        if not self.running:
            return
        if self.pause_event.is_set():
            self.pause_event.clear()
            self.btn_pause.set_text("Resume")
            self.lbl_status.config(text="Paused")
            self._append_log("system", "Paused processing...")
        else:
            self.pause_event.set()
            self.btn_pause.set_text("Pause")
            self._append_log("system", "Resumed processing...")

    # ---------- queue processing ----------
    def _process_queue(self):
        try:
            while True:
                msg = self.gui_queue.get_nowait()
                kind = msg[0]

                if kind == "log":
                    self._append_log(msg[1], msg[2])
                elif kind == "progress":
                    cur, total = msg[1], msg[2]
                    self.progress.configure(maximum=max(total, 1))
                    self.progress["value"] = cur
                    pct = int(cur / total * 100) if total else 0
                    done = total > 0 and cur >= total
                    self.progress.configure(
                        style="Done.Horizontal.TProgressbar" if done else "Accent.Horizontal.TProgressbar")
                    self.lbl_percent.config(text=f"{pct}%", fg=GREEN if done else CYAN)
                elif kind == "status":
                    self.lbl_status.config(text=msg[1])
                elif kind == "chapter":
                    self.lbl_chapter.config(text=msg[1])
                elif kind == "stats":
                    self.lbl_stats.config(text=f"Chapters done: {msg[1]}")
                elif kind == "browser_ready":
                    self.btn_browser.set_text("Browser open")
                    self.btn_start.set_enabled(True)
                elif kind == "browser_failed":
                    self.btn_browser.set_enabled(True)
                    self.btn_browser.set_text("1. Open Browser & Login")
                elif kind == "dialog":
                    messagebox.showinfo(msg[1], msg[2])
                elif kind == "done":
                    self._set_running(False)
                    self.lbl_status.config(text="Idle")
                    self.lbl_chapter.config(text="Idle")
                    self._append_log("system", msg[1])
                    messagebox.showinfo("Status Update", msg[1])
        except queue.Empty:
            pass
        self.after(150, self._process_queue)

    def destroy(self):
        if hasattr(self, "scraper"):
            self.scraper.close()
        super().destroy()


if __name__ == "__main__":
    app = ScraperGUI()
    app.mainloop()