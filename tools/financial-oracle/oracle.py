# Daraza financial oracle
#
# An INDEPENDENT reference implementation of Daraza's interest rules (see FINANCIAL_ENGINE.md), written from the
# written specification using exact rational arithmetic (fractions.Fraction): no floating point anywhere.
# It was used to compute the expected values asserted in app/src/test/.../finance/*.kt.
#
# Usage (Python 3):
#     cd tools/financial-oracle && python3 -c "from oracle import *; show('example', principal=1_000_000,
#         lend=date(2027,1,1), as_of=date(2027,2,1), rate=4, period='M', conv='30/360')"
#
# Codes: period/comp: D daily, W weekly, M monthly, Q quarterly, H half-yearly, Y yearly, C custom (custom=days), A anniversary.
#        conv: "30/360" (30E/360), "A360", "A365", "AA" (actual/actual).   ctype: "S" simple, "C" compound.
#        events = [(date, interest_paid_paise, principal_paid_paise), ...]   (stored allocations, chronological)
# Independent exact-arithmetic reference ("oracle") for Daraza interest, written from the spec, using Fraction only.
from fractions import Fraction as F
from datetime import date, timedelta
import calendar, math

def add_months(d, n):
    y = d.year + (d.month - 1 + n) // 12; m = (d.month - 1 + n) % 12 + 1
    return date(y, m, min(d.day, calendar.monthrange(y, m)[1]))

def d360(a, b):  # 30E/360
    return 360*(b.year-a.year) + 30*(b.month-a.month) + (min(b.day,30)-min(a.day,30))

def parts(a, b, conv):
    if a == b: return []
    if conv == "30/360": return [(d360(a,b), 360)]
    if conv == "A360": return [((b-a).days, 360)]
    if conv == "A365": return [((b-a).days, 365)]
    out = []
    for y in range(a.year, b.year+1):
        s = max(a, date(y,1,1)); e = min(b, date(y+1,1,1)); n = (e-s).days
        if n > 0: out.append((n, 366 if calendar.isleap(y) else 365))
    return out

def basis(conv): return 360 if conv in ("30/360","A360") else 365

def annual(rate_pct, period, conv, custom=None):
    r = F(rate_pct) / 100
    return {"M": r*12, "Q": r*4, "H": r*2, "Y": r, "D": r*basis(conv),
            "W": r*basis(conv)/7, "C": r*basis(conv)/(custom or 1)}[period]

def periodic(ann, comp, conv):
    return {"D": ann/basis(conv), "W": ann*7/basis(conv), "M": ann/12, "Q": ann/4, "H": ann/2, "Y": ann, "A": ann}[comp]

def boundary(lend, comp, k):
    if comp == "D": return lend + timedelta(days=k)
    if comp == "W": return lend + timedelta(days=7*k)
    if comp == "M": return add_months(lend, k)
    if comp == "Q": return add_months(lend, 3*k)
    if comp == "H": return add_months(lend, 6*k)
    return add_months(lend, 12*k)  # Y / A

def rnd(x):  # HALF_UP to integer
    x = F(x); n = math.floor(x + F(1,2)); return n

def simulate(principal, lend, as_of, rate, period, conv, ctype="S", comp=None, custom=None,
             events=(), maturity=None, overdue_rate=None):
    """principal in paise; events = [(date, interest_paid, principal_paid)] chronological; returns dict (paise ints)."""
    ann = annual(rate, period, conv, custom)
    ann_over = annual(overdue_rate, period, conv, custom) if overdue_rate is not None else None
    bounds = []
    if ctype == "C":
        k = 1
        while boundary(lend, comp, k) <= as_of: bounds.append(boundary(lend, comp, k)); k += 1
    bset = {b: i for i, b in enumerate(bounds)}
    bps = {lend, as_of} | set(bounds) | {e[0] for e in events if e[0] <= as_of}
    if maturity and lend < maturity <= as_of: bps.add(maturity)
    P = principal; cap = F(0); acc = F(0); cur = lend; ei = 0
    evs = [e for e in events if e[0] <= as_of]
    for b in sorted(bps):
        if b > cur:
            a = ann_over if (ann_over is not None and maturity and cur >= maturity) else ann
            base = F(P) + (cap if ctype == "C" else 0)
            i = bset.get(b)
            full = ctype == "C" and i is not None and (lend if i == 0 else bounds[i-1]) == cur
            if full: cap += base * periodic(a, comp, conv)
            else:
                acc += sum(base * a * F(d) / F(y) for d, y in parts(cur, b, conv))
            if i is not None: cap += acc; acc = F(0)
            cur = b
        while ei < len(evs) and evs[ei][0] == b:
            _, ip, pp = evs[ei]; ei += 1
            c, ac = rnd(cap), rnd(acc)
            assert ip <= c + ac and pp <= P, "inconsistent"
            fc = min(ip, c); c -= fc; ac -= (ip - fc); P -= pp; cap, acc = F(c), F(ac)
    return {"principal": P, "capitalized": rnd(cap), "accrued": rnd(acc)}

def show(name, **kw):
    r = simulate(**kw); tot = r["capitalized"] + r["accrued"]
    print(f"{name:55s} principal={r['principal']:>10} cap={r['capitalized']:>8} acc={r['accrued']:>8} interest={tot:>8}")
    return r
