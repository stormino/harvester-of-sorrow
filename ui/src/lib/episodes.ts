/** "S01E01–E03, S01E05, S02E01" from ["S01E01", "S01E02", "S01E03", "S01E05", "S02E01"]: runs of a season joined. */
export function episodeRanges(labels: string[]): string {
  const eps = labels.map((l) => /^S(\d+)E(\d+)$/.exec(l)).filter((m): m is RegExpExecArray => !!m)
    .map((m) => ({ s: +m[1], e: +m[2] })).sort((a, b) => a.s - b.s || a.e - b.e);
  const pad = (n: number) => String(n).padStart(2, '0');
  const out: string[] = [];
  for (let i = 0; i < eps.length;) {
    let j = i;
    while (j + 1 < eps.length && eps[j + 1].s === eps[i].s && eps[j + 1].e === eps[j].e + 1) j++;
    const first = `S${pad(eps[i].s)}E${pad(eps[i].e)}`;
    out.push(j > i ? `${first}–E${pad(eps[j].e)}` : first);
    i = j + 1;
  }
  return out.join(', ');
}
