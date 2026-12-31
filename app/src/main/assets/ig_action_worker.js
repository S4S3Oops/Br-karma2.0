(function () {
  "use strict";
  if (window.__prWorkerInjected) return;
  window.__prWorkerInjected = true;

  const cfg = window.__PR_ORDER_CFG__ || {
    orderId: "",
    igUsername: "",
    targetUrl: "",
    action: "follow",
    upperMaxY: 620,
    waitMs: 24000,
    confirmMs: 10000
  };

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  function sendResult(status, reason, extra = {}) {
    const payload = JSON.stringify({
      order_id: cfg.orderId,
      ig_username: cfg.igUsername,
      action: cfg.action,
      target_url: cfg.targetUrl,
      final_url: location.href,
      status,
      reason,
      completed_at: Date.now(),
      ...extra
    });
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.onOrderCompleted === "function") {
        window.AndroidBridge.onOrderCompleted(payload);
      }
    } catch (_) {}
  }

  function isVisible(el) {
    if (!el) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const cs = getComputedStyle(el);
    return cs.display !== "none" && cs.visibility !== "hidden" && parseFloat(cs.opacity) > 0;
  }

  function realClick(el) {
    const t = el.closest("button,a,[role='button']") || el;
    try { t.scrollIntoView({ block: "center", inline: "nearest" }); } catch (_) {}
    ["pointerdown", "mousedown", "mouseup"].forEach((ev) => {
      try { t.dispatchEvent(new MouseEvent(ev, { bubbles: true, cancelable: true })); } catch (_) {}
    });
    try { HTMLElement.prototype.click.call(t); } catch (_) { t.click(); }
  }

  function findFollowBtn() {
    const list = Array.from(document.querySelectorAll("button,[role='button']"))
      .filter((el) => {
        if (!isVisible(el)) return false;
        const r = el.getBoundingClientRect();
        return r.top >= 0 && r.top <= cfg.upperMaxY;
      })
      .sort((a, b) => (a.tagName === "BUTTON" ? -1 : 1) - (b.tagName === "BUTTON" ? -1 : 1));

    for (const el of list) {
      const txt = (el.innerText || el.textContent || "").trim().toLowerCase();
      const aria = (el.getAttribute("aria-label") || "").trim().toLowerCase();
      if (txt.includes("following") || txt.includes("requested") || txt.includes("unfollow")) continue;
      if (aria.includes("following") || aria.includes("requested") || aria.includes("unfollow")) continue;
      if (txt === "follow" || txt === "follow back" || aria.startsWith("follow ")) return el;
    }
    return null;
  }

  function isFollowConfirmed() {
    return Array.from(document.querySelectorAll("button,[role='button']")).some((el) => {
      if (!isVisible(el)) return false;
      const r = el.getBoundingClientRect();
      if (r.top < 0 || r.top > cfg.upperMaxY) return false;
      const txt = (el.innerText || el.textContent || "").trim().toLowerCase();
      const aria = (el.getAttribute("aria-label") || "").trim().toLowerCase();
      return txt.startsWith("following") || txt.startsWith("requested") || aria.includes("following") || aria.includes("requested");
    });
  }

  function findLikeBtn() {
    const svgs = Array.from(document.querySelectorAll("svg[aria-label]"));
    for (const svg of svgs) {
      const label = (svg.getAttribute("aria-label") || "").trim().toLowerCase();
      if (label === "unlike") return { alreadyLiked: true, el: null };
      if (label === "like") {
        const btn = svg.closest("button,[role='button']") || svg;
        if (isVisible(btn)) return { alreadyLiked: false, el: btn };
      }
    }
    return { alreadyLiked: false, el: null };
  }

  async function doFollow() {
    if (/instagram\.com\/(p|reel|reels|tv)\//i.test(location.href)) {
      return { ok: false, status: "skipped", reason: "post_url_not_profile" };
    }
    const t0 = Date.now();
    let clicked = false;
    while (Date.now() - t0 < cfg.waitMs) {
      if (isFollowConfirmed()) return { ok: true, status: "completed", reason: "following_confirmed" };
      const body = (document.body && document.body.innerText || "").toLowerCase();
      if (body.includes("log in") && body.includes("sign up") && !findFollowBtn()) {
        return { ok: false, status: "failed", reason: "login_wall" };
      }
      const btn = findFollowBtn();
      if (btn) {
        realClick(btn);
        clicked = true;
        const c0 = Date.now();
        while (Date.now() - c0 < cfg.confirmMs) {
          if (isFollowConfirmed()) return { ok: true, status: "completed", reason: "clicked_and_confirmed" };
          await sleep(600);
        }
      }
      await sleep(900);
    }
    return { ok: false, status: clicked ? "unconfirmed" : "failed", reason: clicked ? "clicked_follow" : "no_follow_btn" };
  }

  async function doLike() {
    const t0 = Date.now();
    while (Date.now() - t0 < cfg.waitMs) {
      const found = findLikeBtn();
      if (found.alreadyLiked) return { ok: true, status: "completed", reason: "already_liked" };
      if (found.el) {
        realClick(found.el);
        await sleep(1400);
        if (findLikeBtn().alreadyLiked) return { ok: true, status: "completed", reason: "like_confirmed" };
      }
      await sleep(800);
    }
    return { ok: false, status: "failed", reason: "no_like_btn" };
  }

  async function run() {
    if (cfg.action === "like") {
      const r = await doLike();
      sendResult(r.status, r.reason);
      return;
    }
    if (cfg.action === "follow_and_like") {
      const f = await doFollow();
      if (!f.ok) return sendResult(f.status, f.reason);
      const l = await doLike();
      return sendResult(l.ok ? "completed" : l.status, `${f.reason}+${l.reason}`);
    }
    const f = await doFollow();
    sendResult(f.status, f.reason);
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", () => setTimeout(run, 1200), { once: true });
  } else {
    setTimeout(run, 1200);
  }
})();
