#!/usr/bin/env python3
"""
Builds Grab Pro's blocking lists from EasyList, EasyPrivacy and the StevenBlack hosts list.

    python3 tools/build_filters.py <easylist.txt> <easyprivacy.txt> <stevenblack-hosts.txt or existing adhosts.txt> <out-dir>

Writes three files, each starting with a header line "#grabpro <kind> <count>" that the app checks:
  hosts.txt     one host per line: requests to these hosts (and their sub-domains) are blocked
  allow.txt     one host per line: never blocked (EasyList exception rules such as @@||example.com^)
  cosmetic.txt  "*\t<selector>" for page elements hidden on every site,
                "<domain>,<domain>\t<selector>" for elements hidden on those sites only
Only rules that can be applied exactly are kept; anything with conditions this simple engine cannot
check (paths, resource types, domain= limits, scriptlets, procedural selectors) is left out.
"""
import re
import sys
from pathlib import Path

HOST_RULE = re.compile(r'^\|\|([a-z0-9][a-z0-9.\-]*\.[a-z]{2,})\^(\$(.*))?$')
ALLOW_RULE = re.compile(r'^@@\|\|([a-z0-9][a-z0-9.\-]*\.[a-z]{2,})\^(\$(.*))?$')
HOST_LINE = re.compile(r'^(?:0\.0\.0\.0|127\.0\.0\.1)\s+([a-z0-9][a-z0-9.\-]*\.[a-z]{2,})\s*$')
# Options that still mean "block this whole host": none, or ones that only narrow when (never what).
SAFE_OPTS = {'', 'third-party', '3p', 'all', 'popup', 'script', 'image', 'subdocument', 'xmlhttprequest', 'media', 'object', 'ping', 'other', 'stylesheet', 'font', 'websocket'}
# Element selectors: plain CSS only. Procedural or uBlock-only syntax is skipped.
BAD_SELECTOR = re.compile(r':(-abp-|has-text|xpath|matches-css|upward|remove|style|min-text-length|watch-attr|others|if|matches-path)|\+js\(|#\?#|#\$#|#@#')
NEVER = {'localhost', 'localhost.localdomain', 'broadcasthost', 'local', '0.0.0.0'}


def safe_options(opts):
    if not opts:
        return True
    for o in opts.split(','):
        o = o.strip().lstrip('~')
        if o.split('=')[0] not in SAFE_OPTS:
            return False
    return True


def main():
    easylist, easyprivacy, hosts_src, out = sys.argv[1:5]
    out = Path(out)
    out.mkdir(parents=True, exist_ok=True)
    block, allow, generic, specific = set(), set(), set(), {}

    for path in (easylist, easyprivacy):
        for raw in Path(path).read_text(encoding='utf-8', errors='ignore').splitlines():
            line = raw.strip().lower() if not ('##' in raw) else raw.strip()
            if not line or line.startswith('!') or line.startswith('['):
                continue
            if '##' in line and '#@#' not in line and '#?#' not in line and '#$#' not in line:
                domains, sel = line.split('##', 1)
                if not sel or BAD_SELECTOR.search(sel) or sel.startswith('+js') or len(sel) > 300:
                    continue
                if not domains:
                    generic.add(sel)
                else:
                    ds = [d.strip().lower() for d in domains.split(',')]
                    if any(d.startswith('~') or '*' in d for d in ds):
                        continue
                    for d in ds:
                        specific.setdefault(d, set()).add(sel)
                continue
            m = ALLOW_RULE.match(line)
            if m:
                if safe_options(m.group(3) or ''):
                    allow.add(m.group(1))
                continue
            m = HOST_RULE.match(line)
            if m and safe_options(m.group(3) or ''):
                block.add(m.group(1))

    src = Path(hosts_src).read_text(encoding='utf-8', errors='ignore').splitlines()
    for raw in src:
        line = raw.strip().lower()
        m = HOST_LINE.match(line)
        if m:
            block.add(m.group(1))
        elif re.match(r'^[a-z0-9][a-z0-9.\-]*\.[a-z]{2,}$', line):     # the app's own one-host-per-line format
            block.add(line)
    block -= NEVER
    block -= allow

    def write(name, kind, lines):
        lines = sorted(lines)
        (out / name).write_text(f'#grabpro {kind} {len(lines)}\n' + '\n'.join(lines) + '\n', encoding='utf-8')
        print(f'{name}: {len(lines)}')

    write('hosts.txt', 'hosts', block)
    write('allow.txt', 'allow', allow)
    # Group site rules by selector so a selector used on many sites is stored once.
    by_sel = {}
    for d, sels in specific.items():
        for s in sels:
            by_sel.setdefault(s, set()).add(d)
    cos = [f'*\t{s}' for s in generic] + [f'{",".join(sorted(ds))}\t{s}' for s, ds in by_sel.items()]
    write('cosmetic.txt', 'cosmetic', cos)


if __name__ == '__main__':
    main()
