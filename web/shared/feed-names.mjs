// Exact selections can include punctuation that also separates list entries.
// The editor and worker round-trip the spelling and escape literal separators.
export function pinNames(value) {
  if (Array.isArray(value)) return value.map(name => name.trim()).filter(Boolean);
  const names = [];
  let name = "";
  for (let i = 0; i < value.length; i++) {
    const ch = value[i];
    if (ch === "\\" && /[\\,，、]/.test(value[i + 1])) {
      name += value[++i];
    } else if (/[,，、\r\n]/.test(ch)) {
      if (name.trim()) names.push(name.trim());
      name = "";
    } else name += ch;
  }
  if (name.trim()) names.push(name.trim());
  return names;
}

export function pinText(names) {
  return [...new Set(names)].map(name => name.replace(/[\\,，、]/g, "\\$&")).join(",");
}
