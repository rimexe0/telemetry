// The day's social media posts on X and Reddit (owner request 2026-12-30).
// Every post on the page stays hidden until it comes on screen and the
// collector, which keeps the one count for all tabs and browsers, says it may
// be seen. After the last one the page ends there. Nothing is asked of the
// site: posts are only hidden or shown. Runs before cover.js in every page
// and touches no page until cover.js starts it.
globalThis.telemetryPosts = (() => {
  // X has two layouts: the old one marks posts with data-testid. In the one
  // from November 2026 a post is a box with role="article" around an article
  // and an empty link that covers it; its buttons have data-engagement-action
  // and nothing has a time element (seen on x.com, 2026-12-30).
  const SITES = {
    x: {
      hosts: /(^|\.)(x|twitter)\.com$/,
      post: 'article[data-testid="tweet"], [role="article"]:has([data-engagement-action]), article:has([data-engagement-action])',
      link: 'a[href*="/status/"]',
      id: /\/status\/(\d+)/,
      hide: [],
    },
    reddit: {
      hosts: /(^|\.)reddit\.com$/,
      post: "shreddit-post, shreddit-ad-post, .thing.link[data-fullname]",
      link: 'a[href*="/comments/"]',
      id: /\/comments\/([a-z0-9]+)/i,
      // The side columns list more posts beside the feed.
      hide: ["#right-sidebar-container", "#left-sidebar-container reddit-recent-pages", "shreddit-sidebar-ad"],
    },
  };
  const SEEN = "data-telemetry-seen";
  const siteOf = (host) => Object.values(SITES).find((site) => site.hosts.test(host)) || null;

  // The page's stylesheet: posts, and links to posts outside one, such as the
  // pictures on a profile's media page, are hidden until marked as seen. A
  // post inside another, as in X's boxes, shows with the outer one's mark.
  function css(site) {
    const post = `:is(${site.post})`;
    const loose = `${site.link}:not(${post} *)`;
    const unseen = `:not([${SEEN}], [${SEEN}] *)`;
    const rules = [`${post}${unseen}, ${post}${unseen} *, ${loose}${unseen}, ${loose}${unseen} * { visibility: hidden !important; }`];
    if (site.hide.length) rules.push(site.hide.join(", ") + " { display: none !important; }");
    return rules.join("\n");
  }

  // A post's ID on its site. One without a link, such as some ads, is known
  // by its text, so it counts once as well.
  function idOf(site, unit) {
    const own = unit.getAttribute("data-fullname") || (/^t3_/.test(unit.id) ? unit.id : "");
    if (own) return own.replace(/^t3_/, "");
    const links = unit.matches(site.link) ? [unit] : [...unit.querySelectorAll(site.link)];
    // The link on the time, or the one that covers the post, is its own;
    // others can be a quoted post's.
    const link = links.find((candidate) => candidate.querySelector("time") || candidate.parentElement === unit) || links[0];
    const match = link && (link.getAttribute("href") || "").match(site.id);
    if (match) return match[1];
    let hash = 0;
    for (const char of (unit.textContent || "").slice(0, 300)) hash = (hash * 31 + char.codePointAt(0)) | 0;
    return "text" + (hash >>> 0).toString(36);
  }

  const left = (count, perDay) => (count === 0 ? `That was the last of today's ${perDay} posts.` : `${count} ${count === 1 ? "post" : "posts"} left today`);

  // Watches a page. claim(ids, answer) asks which posts may show; told(state)
  // hears { left, perDay } after each answer, and where the page ends.
  function watch({ host, claim, told }) {
    const site = siteOf(host);
    if (!site) return null;
    const units = `${site.post}, ${site.link}`;
    // The space a post must come up before it counts, so the edge of the
    // next one does not.
    const onScreen = new Set();
    const visible = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting) onScreen.add(entry.target);
        else onScreen.delete(entry.target);
      }
      ask();
    }, { rootMargin: "0px 0px -48px 0px" });
    const followed = new Set();
    const allowed = new Set();
    let refused = new Set();
    const asked = new Set();
    let state = null;
    let scanning = false;
    let stopped = false;

    const outer = (node) => node.parentElement && node.parentElement.closest(site.post);
    const marked = (unit) => unit.getAttribute(SEEN) === idOf(site, unit);

    // Finds posts that came or changed. A page may reuse an element for
    // another post, so a mark holds only for the post it was given to.
    function scan() {
      scanning = false;
      if (stopped) return;
      for (const unit of followed) {
        if (!unit.isConnected) {
          followed.delete(unit);
          onScreen.delete(unit);
          visible.unobserve(unit);
        }
      }
      for (const unit of document.querySelectorAll(units)) {
        if (outer(unit)) continue;
        if (unit.hasAttribute(SEEN) && !marked(unit)) unit.removeAttribute(SEEN);
        if (!followed.has(unit)) {
          followed.add(unit);
          visible.observe(unit);
        }
      }
      ask();
      end();
    }
    function soon() {
      if (scanning || stopped) return;
      scanning = true;
      setTimeout(scan, 30);
    }

    // Asks for the posts on screen that are not shown yet, from the top.
    function ask() {
      if (stopped) return;
      const wanted = new Map();
      for (const unit of [...onScreen].sort((a, b) => (a.compareDocumentPosition(b) & 2 ? 1 : -1))) {
        if (!unit.isConnected || marked(unit)) continue;
        const id = idOf(site, unit);
        if (allowed.has(id)) unit.setAttribute(SEEN, id);
        else if (!refused.has(id) && !asked.has(id)) wanted.set(id, unit);
      }
      if (wanted.size === 0) return;
      const ids = [...wanted.keys()].slice(0, 100);
      for (const id of ids) asked.add(id);
      claim(ids, (answer) => {
        for (const id of ids) asked.delete(id);
        if (stopped) return;
        // Without the collector nothing is limited, as with every block.
        const shown = new Set(answer && answer.limited ? answer.shown : ids);
        for (const id of ids) (shown.has(id) ? allowed : refused).add(id);
        if (answer && answer.limited) state = { left: answer.left, perDay: answer.per_day };
        for (const unit of onScreen) {
          const id = idOf(site, unit);
          if (allowed.has(id)) unit.setAttribute(SEEN, id);
        }
        end();
        if (state) told({ ...state, shown: allowed.size, end: endAt() });
      });
    }

    // The first post in the page's own column that may not be seen.
    function firstRefused() {
      if (refused.size === 0) return null;
      let first = null;
      for (const unit of followed) {
        if (!unit.isConnected || marked(unit) || !refused.has(idOf(site, unit)) || unit.closest('aside, nav, header, [data-testid="sidebarColumn"]')) continue;
        if (!first || first.compareDocumentPosition(unit) & 2) first = unit;
      }
      return first;
    }
    function endAt() {
      const unit = firstRefused();
      if (!unit) return null;
      const box = unit.getBoundingClientRect();
      return { top: box.top, left: box.left, width: box.width };
    }

    // Keeps the page from scrolling on past the last post, so it also stops
    // loading more. Scrolling back up stays free.
    const ROOM = 160;
    function scroller(unit) {
      for (let node = unit.parentElement; node && node !== document.body && node !== document.documentElement; node = node.parentElement) {
        if (node.scrollHeight > node.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(node).overflowY)) return node;
      }
      return document.scrollingElement;
    }
    function end() {
      const unit = firstRefused();
      if (!unit) return;
      const over = window.innerHeight - ROOM - unit.getBoundingClientRect().top;
      const column = scroller(unit);
      if (over > 1 && column && column.scrollTop > 0) column.scrollTop = Math.max(0, column.scrollTop - over);
      for (const media of document.querySelectorAll("video, audio")) {
        const post = media.closest(units);
        if (post && !(outer(post) || post).hasAttribute(SEEN)) media.pause();
      }
      if (state) told({ ...state, shown: allowed.size, end: endAt() });
    }

    // A bare link to a post, outside a known post and without a picture of
    // its own, means X changed its layout: the post around it could be read
    // without being counted. The page is then closed.
    function changed() {
      if (site !== SITES.x || /^\/(messages|notifications|i\/chat)/.test(location.pathname)) return "";
      for (const link of document.querySelectorAll(site.link)) {
        if (/\/status\/\d+\/?$/.test(link.getAttribute("href")) && !link.closest(site.post) && !link.querySelector("img, video, [style*='background-image']") && link.getClientRects().length > 0) {
          return "a post outside a known one";
        }
      }
      return "";
    }

    const watcher = new MutationObserver(soon);
    watcher.observe(document.documentElement, { childList: true, subtree: true });
    const again = setInterval(scan, 1000);
    addEventListener("scroll", end, { capture: true, passive: true });
    addEventListener("resize", end);
    scan();
    return {
      changed,
      // Another page in the same tab, or posts left again: what was refused
      // may be asked for again.
      refresh() {
        refused = new Set();
        allowed.clear();
        soon();
      },
      get shown() { return allowed.size; },
      stop() {
        stopped = true;
        clearInterval(again);
        watcher.disconnect();
        visible.disconnect();
        removeEventListener("scroll", end, { capture: true });
        removeEventListener("resize", end);
        for (const unit of document.querySelectorAll(`[${SEEN}]`)) unit.removeAttribute(SEEN);
      },
    };
  }

  return { siteOf, css, idOf, left, watch };
})();
