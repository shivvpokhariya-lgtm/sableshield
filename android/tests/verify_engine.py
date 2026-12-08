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
    ("otp|one time password|verification code",
     "An OTP is being requested — a real bank or company never asks for an OTP on a call", 40),
    ("block|blocked|freeze|suspend|close.*account|urgent|immediately|within.*hour|2 hours|today itself",
     "Urgency / threat — “account blocked” used to rush you", 25),
    ("do not tell|don.t tell|secret|confidential|don.t inform",
     "“Do not tell anyone” — isolation tactic", 20),
    ("password|pin|card number|cvv|bank detail|account number",
     "Password, PIN, or card details are being requested", 30),
    ("prize|won|lottery|gift|offer.*expire|click.*link|download.*app|anydesk|teamviewer",
     "Prize, link, or remote-access app — common scam pattern", 25),
    ("police|arrest|legal|case|fine",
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
    ("band ho jayega|band ho jaega|turant|abhi|jaldi|do ghante",
     "Urgency / threat — “account will be closed” used to rush you", 25),
    ("kisi ko mat|mat batana",
     "“Do not tell anyone” — isolation tactic", 20),
    ("khata number|bank khata",
     "Account details are being requested", 30),
    ("inaam|jeet gaye",
     "Prize lure — common scam pattern", 25),
    ("giraftar|kanuni|jurmana|challan",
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

print()
if all(results):
    print("ALL ENGINE CHECKS PASSED")
    sys.exit(0)
print(f"{results.count(False)} CHECK(S) FAILED — see above; do not edit expectations to pass.")
sys.exit(1)
