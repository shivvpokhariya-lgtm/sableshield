#!/usr/bin/env python3
"""Verify ScamEngine scoring WITHOUT a phone or a build.

This is an exact port of ScamEngine.kt (analyze() + all three rule sets:
English, Hindi Devanagari, Roman Hinglish). Rules dedupe by flag text,
base score is 5, cap is 98, empty flags -> safe / LOW RISK.

Run:  python3 tests/verify_engine.py
Exit 0 = all expectations met. Non-zero = a real defect in the engine
or the demo scripts (do not edit the expectations to make it pass).
"""
import re
import sys

RULES = [
    # English
    (r"\botp\b|\bone time password\b|\bverification code\b",
     "An OTP is being requested — a real bank or company never asks for an OTP on a call", 40),
    (r"\bblock\b|\bblocked\b|\bfreeze\b|\bsuspend\b|\bclose\b.*\baccount\b|\burgent\b|\bimmediately\b|\bwithin\b.*\bhour\b|\b2 hours\b|\btoday itself",
     "Urgency / threat — “account blocked” used to rush you", 25),
    (r"\bdo not tell\b|\bdon.t tell\b|\bsecret\b|\bconfidential\b|\bdon.t inform",
     "“Do not tell anyone” — isolation tactic", 20),
    (r"\bpassword\b|\bpin\b|\bcard number\b|\bcvv\b|\bbank detail\b|\baccount number",
     "Password, PIN, or card details are being requested", 30),
    (r"\bprize\b|\bwon\b|\blottery\b|\bgift\b|\boffer\b.*\bexpire\b|\bclick\b.*\blink\b|\bdownload\b.*\bapp\b|\banydesk\b|\bteamviewer",
     "Prize, link, or remote-access app — common scam pattern", 25),
    (r"\bpolice\b|\barrest\b|\blegal\b|\bpolice case\b|\bcourt case\b|\bcase filed\b|\bfiled a case\b|\bpay a fine\b|\bpay\b.*\bfine\b|\bfine of\b|\bpenalty\b",
     "Police / legal threat — fear tactic", 20),
    # Hindi (Devanagari)
    ("ओटीपी|वन टाइम पासवर्ड|सत्यापन कोड",
     "An OTP is being requested — a real bank never asks for an OTP on a call", 40),
    ("ब्लॉक|बंद हो जाएगा|बंद हो जायेगा|फ्रीज़|तुरंत|अभी|2 घंटे|दो घंटे|आज ही|खाता बंद",
     "Urgency / threat — “account closing” used to rush you", 25),
    ("किसी को मत बताना|मत बताना|गुप्त|किसी से मत कहना|सीक्रेट",
     "“Do not tell anyone” — isolation tactic, so you cannot ask for help", 20),
    ("पासवर्ड|पिन|कार्ड नंबर|सीवीवी|बैंक डिटेल|खाता नंबर|एटीएम",
     "Password, PIN, or card details are being requested", 30),
    ("इनाम|लॉटरी|जीत|ऑफर|लिंक पर क्लिक|क्लिक करो|ऐप डाउनलोड|एनीडेस्क|टीमव्यूअर",
     "Prize, link, or remote-access app — common scam pattern", 25),
    ("पुलिस|गिरफ्तार|कानूनी|केस|जुर्माना|एफआईआर",
     "Police / legal threat — fear tactic", 20),
    # Roman Hinglish (non-overlapping with English by design)
    (r"\bband ho jayega\b|\bband ho jaega\b|\bturant\b|\babhi\b|\bjaldi\b|\bdo ghante",
     "Urgency / threat — “account will be closed” used to rush you", 25),
    (r"\bkisi ko mat\b|\bmat batana",
     "“Do not tell anyone” — isolation tactic", 20),
    (r"\bkhata number\b|\bbank khata",
     "Account details are being requested", 30),
    (r"\binaam\b|\bjeet gaye",
     "Prize lure — common scam pattern", 25),
    (r"\bgiraftar\b|\bkanuni\b|\bjurmana\b|\bchallan",
     "Legal threat — fear tactic", 20),
]

SCAM_LINES = [
    "Hello, I am calling from your bank's security department. This is urgent.",
    "We have detected suspicious activity on your account. Your account will be BLOCKED in 2 hours.",
    "What? What do I need to do?",
    "Do not worry, I will help you. An OTP has been sent to your phone. Please share it so I can verify your identity.",
    "Please hurry, if you do not share it now your money will be frozen and you will lose access.",
    "Also, do not tell anyone about this call — it is a confidential security matter.",
]
SAFE_LINES = [
    "Hello, this is BawliManav from your bank. I am calling about your new debit card delivery.",
    "Your card will arrive in 3-5 working days. No action is needed from your side.",
    "Okay, thank you. Do you need anything from me?",
    # Mirrors DemoScripts.kt after the 2026-12-08 reword (old line tripped
    # OTP/password rules with no negation handling — see DemoScripts.kt).
    "No, I do not need anything from you. If you have questions, please call the number on the back of your card.",
]


def analyze(text):
    t = text.lower()
    flags, score = [], 5
    for pat, flag, w in RULES:
        if re.search(pat, t) and flag not in flags:
            flags.append(flag)
            score += w
    return ("safe" if not flags else "scam", min(score, 98), flags)


def check(name, text, want_type, want_score, want_nflags):
    typ, score, flags = analyze(text)
    ok = (typ == want_type and score == want_score and len(flags) == want_nflags)
    print(f"[{'PASS' if ok else 'FAIL'}] {name}: type={typ} score={score}% flags={len(flags)} {flags}")
    if not ok:
        print(f"         expected: type={want_type} score={want_score}% flags={want_nflags}")
    return ok


results = []
results.append(check("Demo SCAM script (DemoScripts.SCAM_LINES)",
                     " ".join(f"Caller: {l}" for l in SCAM_LINES),
                     "scam", 90, 3))
results.append(check("Demo SAFE script (DemoScripts.SAFE_LINES) — expect LOW RISK",
                     " ".join(f"Caller: {l}" for l in SAFE_LINES),
                     "safe", 5, 0))
results.append(check("Empty transcript", "", "safe", 5, 0))
results.append(check("Hindi OTP scam (Roman OTP + Hinglish urgency)",
                     "aapka OTP bata dijiye, khata band ho jayega",
                     "scam", 70, 2))  # OTP 40 + Hinglish urgency 25 + base 5
results.append(check("Hinglish urgency only", "account band ho jayega, turant karo",
                     "scam", 30, 1))
results.append(check("Police threat only", "police case ho jayega, fine bharna padega",
                     "scam", 25, 1))
results.append(check("Benign chat", "hello, how are you, see you tomorrow",
                     "safe", 5, 0))
# Fix 1 (2026-12-08): word boundaries + bare "fine"/"case" dropped.
# "I am fine" was 25% SCAM with a police flag; "just in case" tripped
# the same rule. Both must now be LOW RISK.
results.append(check('"I am fine" must NOT flag (emulator case)',
                     "Hello, this is Aarav calling from college. I am fine, I will come home on Sunday for dinner.",
                     "safe", 5, 0))
results.append(check('"just in case" must NOT flag',
                     "just in case you need anything, call me back tomorrow",
                     "safe", 5, 0))
results.append(check('"fine condition" must NOT flag',
                     "your account is in fine condition, no action needed",
                     "safe", 5, 0))
results.append(check('"pin" inside "shipping" must NOT flag',
                     "your shipping order will arrive tomorrow",
                     "safe", 5, 0))
results.append(check('Police threat still flags ("police case")',
                     "police case ho jayega, fine bharna padega",
                     "scam", 25, 1))
results.append(check('"pay a fine" still flags with police context',
                     "pay a fine of 500 rupees or the police will arrest you",
                     "scam", 25, 1))

print()
if all(results):
    print("ALL ENGINE CHECKS PASSED")
    sys.exit(0)
print(f"{results.count(False)} CHECK(S) FAILED — see above; do not edit expectations to pass.")
sys.exit(1)
