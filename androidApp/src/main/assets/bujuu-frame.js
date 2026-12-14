/* BUJUU player-frame helper (ported from bujuu-app). Runs at document start in every frame of
   the Live TV web player: blocks popups/new tabs/redirects, hides ad slots, removes invisible
   click-catchers over the video and relays play/pause from the TV remote. */
(function () {
  try {
    if (window.__bujuuFrame) return;
    window.__bujuuFrame = true;
    var host = (location.hostname || "").toLowerCase();
    if (host === "") return;

    var post = function (msg) {
      try { if (window.top !== window) window.top.postMessage(msg, "*"); } catch (e) {}
    };

    /* 1. Popups, new tabs and redirects */
    var noop = function () { return null; };
    try {
      Object.defineProperty(window, "open", { value: noop, writable: false, configurable: false });
    } catch (e) { try { window.open = noop; } catch (e2) {} }

    document.addEventListener("click", function (e) {
      var t = e.target;
      var a = t && t.closest ? t.closest("a[href]") : null;
      if (!a) return;
      var target = (a.getAttribute("target") || "").toLowerCase();
      var href = a.getAttribute("href") || "";
      if (/^javascript:|^#/i.test(href)) return;
      var sameHost = false;
      try { sameHost = new URL(href, location.href).hostname.toLowerCase() === host; } catch (err) {}
      if (target === "_blank" || target === "_top" || target === "_parent" || !sameHost) {
        e.preventDefault();
        e.stopImmediatePropagation();
      }
    }, true);

    /* 2. Keep playing when the app is in the background or in picture-in-picture */
    try {
      var dp = Document.prototype;
      Object.defineProperty(dp, "hidden", { get: function () { return false; }, configurable: true });
      Object.defineProperty(dp, "webkitHidden", { get: function () { return false; }, configurable: true });
      Object.defineProperty(dp, "visibilityState", { get: function () { return "visible"; }, configurable: true });
      Object.defineProperty(dp, "webkitVisibilityState", { get: function () { return "visible"; }, configurable: true });
    } catch (e) {}
    ["visibilitychange", "webkitvisibilitychange", "freeze"].forEach(function (name) {
      var stop = function (ev) { ev.stopImmediatePropagation(); };
      window.addEventListener(name, stop, true);
      document.addEventListener(name, stop, true);
    });

    /* 3. The player's own PiP button opens Android picture-in-picture */
    try {
      Object.defineProperty(Document.prototype, "pictureInPictureEnabled", {
        get: function () { return true; }, configurable: true
      });
      HTMLVideoElement.prototype.requestPictureInPicture = function () {
        post({ bujuu: "pip-request" });
        return Promise.resolve({ width: 0, height: 0, addEventListener: function () {}, removeEventListener: function () {} });
      };
    } catch (e) {}

    /* 4. Play / pause commands from BUJUU, and playing state back to BUJUU */
    window.addEventListener("message", function (e) {
      var d = e.data;
      if (!d || d.bujuu !== "cmd") return;
      var vids = document.querySelectorAll("video");
      for (var i = 0; i < vids.length; i++) {
        var v = vids[i];
        if (d.action === "seek") {
          var delta = Number(d.delta) || 0;
          try {
            var end = isFinite(v.duration) ? v.duration : Infinity;
            v.currentTime = Math.max(0, Math.min(end, v.currentTime + delta));
          } catch (err) {}
        } else if (d.action === "play" || (d.action === "toggle" && v.paused)) {
          var p = v.play();
          if (p && p.catch) p.catch(function () {});
        } else {
          v.pause();
        }
      }
      for (var j = 0; j < window.frames.length; j++) {
        try { window.frames[j].postMessage(d, "*"); } catch (err) {}
      }
    });
    var report = function (e) {
      var v = e.target;
      if (v && v.tagName === "VIDEO") post({ bujuu: "state", playing: !v.paused && !v.ended });
    };
    ["play", "playing", "pause", "ended"].forEach(function (name) {
      document.addEventListener(name, report, true);
    });

    /* 5. Cosmetic blocking: hide ad slots and ad links */
    var css =
      ".adsbygoogle,ins.adsbygoogle,[id^='google_ads'],[id^='div-gpt-ad'],[id^='ad_'],[class^='ad-banner']," +
      "[class*='popunder'],[id*='popunder'],[class*='adsbox'],[class*='ad-container'],[class*='ads-container']," +
      "iframe[src*='doubleclick'],iframe[src*='googlesyndication'],iframe[src*='adsterra'],iframe[src*='monetag']," +
      "a[href*='clickadu'],a[href*='adsterra'],a[href*='propeller'],a[href*='monetag'],a[href*='popads']," +
      "a[href*='/aff_c'],a[href*='onclick']" +
      "{display:none!important;visibility:hidden!important;pointer-events:none!important}";
    var addStyle = function () {
      try {
        var s = document.createElement("style");
        s.setAttribute("data-bujuu", "1");
        s.textContent = css;
        (document.head || document.documentElement).appendChild(s);
      } catch (e) {}
    };
    if (document.documentElement) addStyle();
    else document.addEventListener("DOMContentLoaded", addStyle);

    /* 6. Remove invisible full-screen click-catchers placed over the player */
    var sweep = function () {
      var body = document.body;
      if (!body) return;
      var vw = window.innerWidth, vh = window.innerHeight;
      var kids = body.children;
      for (var i = kids.length - 1; i >= 0; i--) {
        var el = kids[i];
        var tag = el.tagName;
        if (tag === "SCRIPT" || tag === "STYLE" || tag === "LINK" || tag === "VIDEO") continue;
        if (el.querySelector && el.querySelector("video")) continue;
        var cs = window.getComputedStyle(el);
        if (cs.position !== "fixed" && cs.position !== "absolute") continue;
        if ((parseInt(cs.zIndex, 10) || 0) < 100) continue;
        var r = el.getBoundingClientRect();
        if (r.width < vw * 0.6 || r.height < vh * 0.6) continue;
        if ((el.innerText || "").trim().length > 40) continue;
        if (tag === "A" || tag === "IFRAME" || parseFloat(cs.opacity) < 0.2 ||
            (el.querySelector && el.querySelector("a[target='_blank'], iframe"))) {
          el.remove();
        }
      }
    };
    var scheduled = false;
    var schedule = function () {
      if (scheduled) return;
      scheduled = true;
      setTimeout(function () { scheduled = false; sweep(); }, 250);
    };
    var startObserver = function () {
      try {
        new MutationObserver(schedule).observe(document.documentElement, { childList: true, subtree: true });
      } catch (e) {}
      setInterval(sweep, 2000);
      schedule();
    };
    if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", startObserver);
    else startObserver();
  } catch (e) {}
})();
