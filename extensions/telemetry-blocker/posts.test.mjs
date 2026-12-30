// Runs posts.js against small fake pages: node posts.test.mjs
// What needs a real layout, scrolling and hiding, was checked on live X and
// Reddit pages (docs/verification.md).
import fs from "node:fs";
import vm from "node:vm";
const src = fs.readFileSync(new URL("./posts.js", import.meta.url), "utf8");
const check = (name, ok, got) => { console.log(ok ? "ok  " : "FAIL", name, ok ? "" : JSON.stringify(got)); if (!ok) process.exitCode = 1; };
const ctx = {};
vm.createContext(ctx);
vm.runInContext(src, ctx);
const T = ctx.telemetryPosts;
const x = T.siteOf("x.com"), reddit = T.siteOf("www.reddit.com");
check("X and Reddit are known, on every address", x && reddit && T.siteOf("mobile.twitter.com") === x && T.siteOf("old.reddit.com") === reddit);
check("other sites are not", !T.siteOf("notx.com") && !T.siteOf("youtube.com") && !T.siteOf("x.com.evil.example"));

// A post as an element: its links, in order, with what each holds.
const unit = ({ id = "", name = null, links = [], text = "", isLink = false }) => {
  const node = { id, textContent: text, getAttribute: (key) => (key === "data-fullname" ? name : key === "href" && isLink ? links[0].href : null), matches: () => isLink, querySelector: () => null, parentElement: {} };
  const all = links.map((link) => ({ getAttribute: () => link.href, querySelector: (q) => (q === "time" && link.time ? {} : null), parentElement: link.covers ? node : {} }));
  node.querySelectorAll = () => all;
  return node;
};
check("old X: the link on the time is the post's own, not a quoted one's",
  T.idOf(x, unit({ links: [{ href: "/other/status/77" }, { href: "/me/status/12", time: true }] })) === "12");
check("new X: the link that covers the post is its own",
  T.idOf(x, unit({ links: [{ href: "/other/status/77" }, { href: "/me/status/12", covers: true }] })) === "12");
check("a picture on a media page is its post", T.idOf(x, unit({ isLink: true, links: [{ href: "/me/status/12/photo/1" }] })) === "12");
check("Reddit's own ID is used, new and old", T.idOf(reddit, unit({ id: "t3_1abc" })) === "1abc" && T.idOf(reddit, unit({ name: "t3_1abc" })) === "1abc");
check("a link to a Reddit post is that post", T.idOf(reddit, unit({ isLink: true, links: [{ href: "/r/art/comments/1abc/title/" }] })) === "1abc");
const ad = (text) => T.idOf(x, unit({ text }));
check("an ad without a link counts once by its text", ad("Buy this") === ad("Buy this") && ad("Buy this") !== ad("Buy that") && ad("Buy this").length <= 64);
check("a post inside an allowed one is not hidden", T.css(x).includes(":not([data-telemetry-seen], [data-telemetry-seen] *)"));
check("Reddit's side columns of posts are hidden", T.css(reddit).includes("#right-sidebar-container"));
check("the wording", T.left(1, 100) === "1 post left today" && T.left(40, 100) === "40 posts left today" && T.left(0, 100) === "That was the last of today's 100 posts.");
