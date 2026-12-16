// Prints the first valid JSON object/array found in stdin (wrangler mixes logs and JSON).
const s = require("fs").readFileSync(0, "utf8");
for (let i = 0; i < s.length; i++) {
  const c = s[i];
  if (c !== "{" && c !== "[") continue;
  const close = c === "{" ? "}" : "]";
  for (let j = s.lastIndexOf(close); j > i; j = s.lastIndexOf(close, j - 1)) {
    try { process.stdout.write(JSON.stringify(JSON.parse(s.slice(i, j + 1)))); process.exit(0); } catch { }
  }
}
process.exit(3);
