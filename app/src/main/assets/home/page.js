"use strict";
// Everything from the phone is put in as text, never as markup: names and notes come from strangers, too.
const $ = id => document.getElementById(id);
let words = {}, act = false, tab = "log", rows = [], shown = 0, timer;

function make(kind, text, name) { const e = document.createElement(kind); if (text) e.textContent = text; if (name) e.className = name; return e; }
async function ask(path, body) {
  const answer = await fetch("/api/" + path, body ? { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) } : undefined);
  if (answer.status === 401 && path !== "enter") { door(); throw new Error("401"); }
  if (!answer.ok) throw new Error(answer.status);
  return answer.json();
}
function door() { clearInterval(timer); $("main").hidden = $("leave").hidden = true; $("enter").hidden = false; $("list").replaceChildren(); $("live").replaceChildren(); $("code").focus(); }
const length = s => Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0");
const who = row => row.name || row.number || row.app || words.hidden;

function button(text, path, body) { const b = make("button", text); b.onclick = () => { b.disabled = true; ask(path, body).catch(() => {}).finally(() => { b.disabled = false; }); }; return b; }
function item(row) {
  const li = make("li"), top = make("div", "", "top"), left = make("div");
  left.append(make("strong", who(row)));
  const kind = tab === "log" ? ({ 1: words.incoming, 2: words.outgoing, 3: words.missed })[row.type] : tab === "recordings" ? (row.in ? words.incoming : words.outgoing) : "";
  left.append(make("div", [row.name && row.number, row.app, kind, row.at && new Date(row.at).toLocaleString(), row.seconds && length(row.seconds)].filter(Boolean).join(" · "), "dim"));
  top.append(left);
  if (act && row.number) top.append(button(words.call, "call", { number: row.number }));
  li.append(top);
  for (const text of [row.message, row.note, row.text]) if (text) li.append(make("div", text, "text"));
  if (tab === "recordings") {
    const sound = make("audio"); sound.controls = true; sound.preload = "none"; sound.src = "/sound/" + row.id;
    const save = make("a", words.save); save.href = "/sound/" + row.id + "?save=1";
    li.append(sound, save);
  }
  return li;
}
function draw() {
  const wanted = $("search").value.toLowerCase();
  const found = rows.filter(row => !wanted || [row.name, row.number, row.app, row.note, row.text, row.message].some(t => t && t.toLowerCase().includes(wanted))).slice(0, 500);
  $("list").replaceChildren(...(found.length ? found.map(item) : [make("li", words.none, "dim")]));
}
async function open(name) {
  tab = name; const mine = ++shown;
  for (const b of $("tabs").children) b.setAttribute("aria-current", b.dataset.tab === name);
  const got = await ask(name).catch(() => null);
  if (got && mine === shown) { rows = got; draw(); }
}
async function live() {
  const calls = await ask("live").catch(() => []);
  $("live").replaceChildren(...calls.map(call => {
    const box = make("div", "", "call top"); box.append(make("strong", who(call)), make("span", call.state === "active" && call.since ? length(Math.max(0, Math.round((Date.now() - call.since) / 1000))) : "…", "dim"));
    if (act) { if (call.state === "ringing") box.append(button(words.answer, "answer", { id: call.id })); box.append(button(words.hangup, "hangup", { id: call.id })); }
    return box;
  }));
}
async function start() {
  const about = await ask("about").catch(() => null);
  if (!about) return;
  words = about.words; act = about.act;
  $("enter").hidden = true; $("main").hidden = $("leave").hidden = false; $("leave").textContent = words.leave; $("search").placeholder = words.search;
  $("tabs").replaceChildren(...["log", "contacts", "recordings", "messages"].map(name => { const b = make("button", words[name]); b.dataset.tab = name; b.onclick = () => open(name); return b; }));
  clearInterval(timer); timer = setInterval(live, 2000); live(); open("log");
}
$("enter").onsubmit = event => { event.preventDefault(); ask("enter", { code: $("code").value }).then(() => { $("code").value = ""; $("wrong").textContent = ""; start(); }).catch(e => { $("wrong").textContent = e.message === "429" ? "Too many tries. Wait a minute." : "This code is not right."; }); };
$("leave").onclick = () => ask("leave", {}).catch(() => {}).finally(door);
$("search").oninput = draw;
start();
