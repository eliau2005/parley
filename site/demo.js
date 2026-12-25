/* The moving picture of the app at the top of the home pages. It is drawn after the real screens (Conversation.kt, PlayerBar.kt,
   VoiceRibbon.kt and CallRow.kt; one px here is one dp there) and may show nothing the app does not do: compare it with new
   screenshots when those screens change. All its words are in the page, in the block with id="demo-words".

   Without this script, and for people who asked for less movement until they press play, the screenshot below it stays. */
(() => {
  const source = document.getElementById("demo-words");
  const phone = document.querySelector(".hero .phone");
  if (!source || !phone || !window.IntersectionObserver || !window.ResizeObserver) return;
  const words = JSON.parse(source.textContent);

  const WIDTH = 411, HEIGHT = 891, LIST = 585;
  const FROM = 17, SPEED = 2;                     // the call plays from 0:17 at the app's speed 2×
  const TYPE = 10, FOUND = 11.6, END = 15.5;      // seconds: search opens, the answers appear, back to the call
  const CALL = 94;                                // the length of the call

  const make = (name, parent, text) => {
    const element = document.createElement("div");
    element.className = name;
    if (text) element.textContent = text;
    parent?.append(element);
    return element;
  };
  const svg = (parent, box, content, name = "") => {
    parent.insertAdjacentHTML("beforeend", `<svg class="${name}" viewBox="${box}" aria-hidden="true">${content}</svg>`);
    return parent.lastElementChild;
  };
  const ICONS = {
    back: "M20 11H7.830l5.590-5.590L12 4l-8 8 8 8 1.410-1.410L7.830 13H20z",
    search: "M15.500 14h-.79l-.28-.27A6.470 6.470 0 0 0 16 9.500 6.500 6.500 0 1 0 9.500 16c1.610 0 3.090-.59 4.230-1.570l.27.28v.79l5 4.990L20.490 19zm-6 0a4.500 4.500 0 1 1 0-9 4.500 4.500 0 0 1 0 9z",
    more: "M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4zm0 2a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm0 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4z",
    close: "M19 6.410L17.590 5 12 10.590 6.410 5 5 6.410 10.590 12 5 17.590 6.410 19 12 13.410 17.590 19 19 17.590 13.410 12z",
    notes: "M3 18h12v-2H3zM3 6v2h18V6zm0 7h18v-2H3z",
    cloudDone: "M19.350 10.040A7.490 7.490 0 0 0 12 4C9.110 4 6.600 5.640 5.350 8.040A5.994 5.994 0 0 0 0 14c0 3.310 2.690 6 6 6h13a5 5 0 0 0 .35-9.960zM19 18H6a4 4 0 0 1 0-8h.71a5.500 5.500 0 0 1 10.790 1.500v.5H19a3 3 0 0 1 0 6zm-9-3.820l-2.090-2.090L6.500 13.500 10 17l6.010-6.010-1.410-1.410z",
    cloud: "M19.35 10.04A7.49 7.49 0 0 0 12 4C9.11 4 6.6 5.64 5.35 8.04A5.994 5.994 0 0 0 0 14c0 3.310 2.690 6 6 6h13a5 5 0 0 0 .35-9.960zM19 18H6a4 4 0 0 1 0-8h.71a5.500 5.500 0 0 1 10.790 1.500v.5H19a3 3 0 0 1 0 6z",
    missing: "M12 4a7 7 0 0 1 7 7v1h-2.920L21 16.920V11A9 9 0 0 0 6.620 3.880l1.430 1.430A6.970 6.970 0 0 1 12 4zM2.100 2.100L.69 3.510l3.750 3.750A8.940 8.940 0 0 0 3 12v7a2 2 0 0 0 2 2h4v-8H5v-1c0-1.200.31-2.320.86-3.300L15 17.830V21h3.170l1 1H12v2h7c.34 0 .65-.1.93-.24l.56.550 1.410-1.410z",
    pause: "M6 19h4V5H6zm8-14v14h4V5z",
    play: "M8 5v14l11-7z",
    check: "M9 16.170L4.830 12l-1.420 1.410L9 19 21 7l-1.410-1.410z",
    incoming: "M20 5.410L18.590 4 7 15.590V9H5v10h10v-2H8.410z",
    outgoing: "M9 5v2h6.590L4 18.590 5.410 20 17 8.410V15h2V5z",
    again: "M12 5V1L7 6l5 5V7a6 6 0 1 1-6 6H4a8 8 0 1 0 8-8z",
  };
  const icon = (parent, name, look = "") => svg(parent, "0 0 24 24", `<path d="${ICONS[name]}"/>`, look);
  // A circle with waves, one of them at the top.
  const wavy = (waves, depth) => "M" + Array.from({ length: 90 }, (_, i) => {
    const angle = i / 45 * Math.PI, radius = 50 * (1 - depth + depth * Math.cos(waves * angle));
    return `${(50 + radius * Math.sin(angle)).toFixed(1)} ${(50 - radius * Math.cos(angle)).toFixed(1)}`;
  }).join("L") + "Z";
  const SHAPES = {
    clover: ["5 5 90 90", '<use href="#clover"/>'],
    pentagon: ["0 0 48 46", '<path d="M20 2.500a6 6 0 0 1 8 0l16 12a6 6 0 0 1 2 7l-6 18a6 6 0 0 1-6 4.500H14a6 6 0 0 1-6-4.500l-6-18a6 6 0 0 1 2-7z"/>'],
    hexagon: ["2 0 96 100", `<path d="${wavy(6, .045)}"/>`],
    seven: ["1 0 98 98", `<path d="${wavy(7, .05)}"/>`],
    cookie: ["0 0 100 98", '<use href="#cookie"/>'],
  };
  const avatar = (parent, name, shape) => {
    const box = make("avatar", parent);
    svg(box, ...SHAPES[shape]);
    make("letter", box, [...name].find(c => /\p{L}/u.test(c)));
  };
  const clock = seconds => `${Math.floor(seconds / 60)}:${String(Math.floor(seconds % 60)).padStart(2, "0")}`;

  // The call.
  const app = make("demo");
  app.setAttribute("aria-hidden", "true");
  const call = make("screen call", app);
  const top = make("bar", call);
  icon(top, "back", "mirror");
  avatar(top, words.person, words.calls[0].shape);
  const who = make("who", top);
  make("name", who, words.person);
  make("when", who, words.when);
  icon(top, "search");
  icon(top, "more");
  const list = make("list", make("view", call));
  let at = .8;
  const turns = words.lines.map(([side, text], index) => {
    const length = 1.5 + text.length * .11, start = at;
    at += length + .7;
    const first = index === 0 || words.lines[index - 1][0] !== side;
    const last = index === words.lines.length - 1 || words.lines[index + 1][0] !== side;
    const line = make(`line ${side}${first ? " first" : ""}${last ? " last" : ""}`, list);
    if (first) {
      const label = make("label", line);
      make("speaker", label, side === "me" ? words.me : words.person);
      make("time", label, clock(start));
    }
    make("said", line, text);
    return { side, start, end: start + length, line };
  });
  const player = make("player", call);
  const bars = turns.map(({ side, start, end }) =>
    `<rect class="${side}" x="${start / CALL * 371}" y="${side === "me" ? 0 : 31}" width="${(end - start) / CALL * 371}" height="25" rx="4"/>`).join("");
  const ribbon = make("ribbon", player);
  svg(ribbon, "0 0 371 56", `<path d="M0 27h371v2H0z"/>${bars}`, "ahead");
  const played = svg(ribbon, "0 0 371 56", `<path d="M0 27h371v2H0z"/>${bars}`, "heard");
  const handle = make("handle", ribbon);
  const times = make("times", player);
  const now = make("", times);
  make("speed", times, `${SPEED}×`);
  make("", times, clock(CALL));
  const controls = make("controls", player);
  const ten = '<text x="12" y="15.600" text-anchor="middle">10</text>';
  svg(make("ten", controls), "0 0 24 24", `<path d="${ICONS.again}"/>${ten}`);
  icon(make("main", controls), "pause");
  svg(make("ten", controls), "0 0 24 24", `<path transform="matrix(-1 0 0 1 24 0)" d="${ICONS.again}"/>${ten}`);
  make("where", player, words.where);

  // The library.
  const library = make("screen library", app);
  const field = make("field", library);
  icon(field, "search");
  const typed = make("typed", field);
  icon(field, "close", "close");
  icon(field, "more");
  const tabs = make("tabs", library);
  words.tabs.forEach((text, i) => make(i ? "" : "on", tabs, text));
  const chips = make("chips", library);
  words.filters.forEach((text, i) => {
    const chip = make(i ? "" : "on", chips);
    if (!i) icon(chip, "check");
    chip.append(text);
  });
  words.calls.forEach(({ day, name, shape, time, way, app: through, said, audio }) => {
    if (day) make("day", library, day);
    const row = make("row", library);
    avatar(row, name, shape);
    const text = make("text", row);
    const one = make("one", text);
    make("name", one, name);
    make("time", one, time);
    const two = make("two", text);
    icon(two, way, "mirror");
    make("through", two, through);
    icon(two, "notes", "mirror");
    icon(two, audio, audio);
    const [before, after] = said.split(words.search);
    const snippet = make("snippet", text, before);
    const mark = document.createElement("mark");
    mark.textContent = words.search;
    snippet.append(mark, after);
  });

  let shown = {};
  const change = (key, value, apply) => { if (shown[key] !== value) { shown[key] = value; apply(value); } };
  const draw = t => {
    const position = FROM + Math.min(t, TYPE) * SPEED;
    const current = turns.findLastIndex(turn => turn.start <= position);
    change("line", current, line => {
      turns.forEach((turn, i) => turn.line.classList.toggle("current", i === line));
      // As in the app: the line that is heard goes to a third of the way down.
      const to = Math.max(0, Math.min(turns[line].line.offsetTop - LIST / 3, list.offsetHeight - LIST));
      list.style.transform = `translateY(${-to}px)`;
    });
    change("second", clock(position), text => { now.textContent = text; });
    const x = position / CALL * 371;
    played.style.clipPath = `inset(0 ${371 - x}px 0 0)`;
    handle.style.transform = `translateX(${x - 2}px)`;
    change("library", t >= TYPE - .3, on => app.classList.toggle("searching", on));
    const letters = [...words.search];
    change("typed", Math.max(0, Math.min(letters.length, Math.floor((t - TYPE - .3) / .13))), n => {
      typed.textContent = letters.slice(0, n).join("");
      typed.classList.toggle("empty", !n);
      if (!n) typed.textContent = words.hint;
    });
    change("found", t >= FOUND, on => app.classList.toggle("found", on));
  };

  const button = document.createElement("button");
  button.type = "button";
  button.className = "demo-button";
  const toggle = icon(button, "play");
  const holder = document.createElement("div");
  holder.className = "demo-holder";
  phone.replaceWith(holder);
  holder.append(phone, button);
  const picture = phone.querySelector("img");

  let time = 0, before = null, frame = 0, inView = false, started = false;
  let wanted = !matchMedia("(prefers-reduced-motion: reduce)").matches;
  const tick = stamp => {
    // A tab that slept must not jump ahead.
    time += Math.min(.1, (stamp - (before ?? stamp)) / 1000);
    before = stamp;
    if (time >= END) time = 0;
    draw(time);
    frame = requestAnimationFrame(tick);
  };
  const update = () => {
    button.setAttribute("aria-label", wanted ? words.pause : words.play);
    toggle.firstElementChild.setAttribute("d", wanted ? ICONS.pause : ICONS.play);
    const run = wanted && inView;
    if (run && !started) {
      started = true;
      holder.append(app);
      holder.setAttribute("role", "group");
      holder.setAttribute("aria-label", words.about);
      new ResizeObserver(() => { app.style.transform = `scale(${picture.offsetWidth / WIDTH}, ${picture.offsetHeight / HEIGHT})`; }).observe(picture);
      draw(0);
    }
    if (run && !frame) { before = null; frame = requestAnimationFrame(tick); }
    if (!run && frame) { cancelAnimationFrame(frame); frame = 0; }
  };
  button.addEventListener("click", () => { wanted = !wanted; update(); });
  new IntersectionObserver(([entry]) => { inView = entry.isIntersecting; update(); }, { threshold: .4 }).observe(holder);
  update();
})();
