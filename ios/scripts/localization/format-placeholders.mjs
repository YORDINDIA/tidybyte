/** Every format specifier in a string, in order, as `{ token, index }`. */
export function scanPlaceholders(text) {
  const pattern = /%(?:(\d+)\$)?[-+ #0\x27]*(?:\d+)?(?:\.(\d+))?(?:ll|hh|l|h|z|q|j|t|L)?([@diufsxXoOeEgGcCpaA]|%)/g;
  const found = [];
  let match;
  while ((match = pattern.exec(text)) !== null) {
    found.push({ token: match[3] === '%' ? '%%' : match[3], positional: match[1], raw: match[0], index: match.index });
  }
  return found;
}

/** Escape sequences consume no argument. Keep length modifiers because %d and %lld read different widths. */
function argumentsOf(text) {
  return scanPlaceholders(text).filter((match) => match.token !== '%%').map((match, index) => ({
    ...match,
    type: match.raw.match(/(?:ll|hh|[lhzqjtL])?.$/)[0],
    position: match.positional ? Number(match.positional) : index + 1,
  }));
}

function sameSignature(source, translation) {
  const signature = (args) => args.map(({ position, type }) => `${position}:${type}`).sort();
  const expected = signature(source);
  const actual = signature(translation);
  return expected.length === actual.length && expected.every((arg, index) => arg === actual[index]);
}

export function argumentsMatch(english, translated) {
  return sameSignature(argumentsOf(english), argumentsOf(translated));
}

/** Pin each reordered argument to its source position when types identify a unique mapping. */
export function positionalize(english, translated) {
  const source = argumentsOf(english);
  const target = argumentsOf(translated);
  if (source.length !== target.length || sameSignature(source, target)) return translated;
  const positions = new Map(source.map(({ type, position }) => [type, position]));
  if (positions.size !== source.length) return translated;

  let result = '';
  let cursor = 0;
  for (const match of target) {
    const position = positions.get(match.type);
    if (position === undefined) return translated;
    positions.delete(match.type);
    const bare = match.raw.replace(/^%(?:\d+\$)?/, '');
    result += translated.slice(cursor, match.index) + `%${position}$${bare}`;
    cursor = match.index + match.raw.length;
  }
  return result + translated.slice(cursor);
}
