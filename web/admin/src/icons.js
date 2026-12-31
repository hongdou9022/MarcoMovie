import { h } from "vue";

// Local SVGs keep both builds independent of icon fonts and remote assets.
const paths = {
  updates: "M12 22V2m-7 7 7-7 7 7",
  sites: "M4 3h16q2 0 2 2v14q0 2-2 2H4q-2 0-2-2V5q0-2 2-2Z M10 8l6 4-6 4Z",
  feeds: "M2 7l10-5 10 5-10 5Z M2 12l10 5 10-5 M2 17l10 5 10-5",
  subscription_lines: "M15 6a3 3 0 1 1-6 0 3 3 0 0 1 6 0 M8 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0 M22 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0 M6 15l4.5-6 M18 15l-4.5-6",
  custom_lines: "M2 7h12m6 0h2M2 17h3m6 0h11 M20 7a3 3 0 1 1-6 0 3 3 0 0 1 6 0 M11 17a3 3 0 1 1-6 0 3 3 0 0 1 6 0",
  live: "M7 2l5 5 5-5 M4 7h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V9q0-2 2-2Z",
  preview: "M3 3a18 18 0 0 1 18 18 M3 10a11 11 0 0 1 11 11 M6.5 19a1.75 1.75 0 1 1-3.5 0 1.75 1.75 0 1 1 3.5 0",
  metadata: "M4 3h16q2 0 2 2v14q0 2-2 2H4q-2 0-2-2V5q0-2 2-2Z M7 3v18M17 3v18 M2 12h20 M2 7.5h5m10 0h5 M2 16.5h5m10 0h5",
  devices: "M10 2h4l.8 2.5 2 .9 2.4-1.1L22 8l-1.8 2 .2 2-.2 2 1.8 2-2.8 3.7-2.4-1.1-2 .9L14 22h-4l-.8-2.5-2-.9-2.4 1.1L2 16l1.8-2-.2-2 .2-2L2 8l2.8-3.7 2.4 1.1 2-.9Z M15.5 12a3.5 3.5 0 1 1-7 0 3.5 3.5 0 1 1 7 0",
  users: "M16.5 7a4.5 4.5 0 1 1-9 0 4.5 4.5 0 0 1 9 0 M3 22v-1q0-6 9-6t9 6v1",
  backup: "M7 21V3L2 8m5-5 5 5 M17 3v18l-5-5m5 5 5-5",
  jobs: "M8 4H6q-2 0-2 2v14q0 2 2 2h12q2 0 2-2V6q0-2-2-2h-2 M8 3q0-1 1-1h6q1 0 1 1v3H8Z M8 11h8 M8 16h5",
  sun: "M17 12a5 5 0 1 1-10 0 5 5 0 0 1 10 0 M12 1v2m0 18v2M1 12h2m18 0h2 M4 4l1.5 1.5m13 13L20 20M4 20l1.5-1.5m13-13L20 4",
  moon: "M21.5 14.4A10 10 0 1 1 9.6 2.5a9.4 9.4 0 0 0 11.9 11.9Z",
  system: "M4 3h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V5q0-2 2-2ZM12 17v4m-5 0h10",
  logout: "M10 3H5Q3 3 3 5v14q0 2 2 2h5M9 12h13l-5-5m5 5-5 5",
  menu: "M3 5h18M3 12h18M3 19h18",
  close: "M5 5l14 14M5 19 19 5",
  down: "m5 9 7 7 7-7",
  arrow: "M12 21V3l-7 7m7-7 7 7",
  tag: "M3 11 12 2h8q2 0 2 2v8l-9 9q-1.5 1.5-3 0l-7-7q-1.5-1.5 0-3ZM17 7h.3",
  import: "M12 16V2L7 7m5-5 5 5M3 14v5q0 2 2 2h14q2 0 2-2v-5",
  plus: "M3 12h18M12 3v18",
  search: "M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0ZM16 16l6 6",
  edit: "M3 16 16 3q2-2 4 0l1 1q2 2 0 4L8 21l-6 1ZM14 5l5 5",
  trash: "M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7",
  more: "M4 12h.1m7.9 0h.1m7.9 0h.1",
  refresh: "M21 10A9 9 0 1 0 20 17 M21 3v7h-7",
  play: "M6 3.8q0-1.7 1.5-.8L21 11q1.4 1 0 2L7.5 21Q6 22 6 20Z",
  star: "M12 2l3.1 6.4 7 1-5 5 1.2 7-6.3-3.3-6.3 3.3 1.2-7-5-5 7-1Z",
  peaks: "M1 19l6.5-11 3.5 6L16.5 4 23 19Z",
  cloud: "M6.5 19a5 5 0 1 1 0-10 6.5 6.5 0 0 1 12.6 1A4.6 4.6 0 0 1 18 19Z",
  tree: "M8 2 3 10h3l-5 7h14l-5-7h3ZM8 17v5M16 7l2-3 4 7h-2l3 6h-5m0 0v4",
  sound: "M2 10v4m5-9v14m5-17v20m5-15v10m5-8v6",
  reel: "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0ZM16 20l6 1M12 7h.1M7 12h.1M17 12h.1M12 17h.1"
};

export const icon = (name, size = 20) => h("svg", {
  width: size, height: size, viewBox: "0 0 24 24", "aria-hidden": "true",
  stroke: "currentColor", "stroke-width": name === "more" ? 3.6 : 1.8,
  "stroke-linecap": "round", "stroke-linejoin": "round",
  fill: ["play","peaks"].includes(name) ? "currentColor" : "none"
}, [h("path", {d: paths[name]})]);

export function brand() {
  return h("div",{class:"brand"},[
    h("svg",{viewBox:"0 0 48 34",width:48,height:34,"aria-hidden":"true"},[
      h("path",{d:"M12 31a9.5 9.5 0 1 1 0-19 13 13 0 0 1 25.1-.4A9.8 9.8 0 0 1 36 31Z",fill:"none",stroke:"currentColor","stroke-width":3.5}),
      h("path",{d:"M20 13q0-2 2-1l8 5q2 1.3 0 2.6l-8 5q-2 1-2-1Z",fill:"currentColor"})
    ]),"CloudTV"
  ]);
}

const marks=["play","star","peaks","live","cloud","tree","sound","reel"];
export const itemIcon = index => h("span",{class:["item-icon","mark-"+index%marks.length]},icon(marks[index%marks.length],22));
