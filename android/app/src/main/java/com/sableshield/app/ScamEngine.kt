package com.sableshield.app

/**
 * SableShield rule engine — direct port of the web demo's ruleBased().
 * Same patterns, same weights, same scoring. No ML, no network: pure
 * keyword + tactic matching, so it works offline and never fails.
 *
 * Three pattern sets run together, because real Indian scam calls mix
 * all three: English, Hindi (Devanagari, as the Shruti model outputs),
 * and Roman Hinglish ("account block ho jayega", "kisi ko mat batana").
 * The match patterns stay multilingual — the flag text shown to the
 * user is always English, because the app UI is purely English.
 */
object ScamEngine {

    /** At or above this score a verdict is a scam; below it, LOW RISK. */
    const val SCAM_THRESHOLD = 35

    data class Verdict(
        val type: String, // "scam" or "safe"
        val title: String,
        val score: String,
        val sub: String,
        val flags: List<String>,
        val safe: List<String>
    )

    // regex -> flag text -> score weight
    private data class Rule(val pattern: String, val flag: String, val weight: Int)

    // Word boundaries (\b) on every single-word alternative, so a
    // trigger never matches inside another word ("pin" in "shipping",
    // "won" in "wonderful", "case" in "showcase"). Two bare words are
    // dropped entirely because a boundary cannot save them: "fine"
    // also means "I am fine", and "case" also means "just in case" —
    // both now need penalty/legal context ("pay a fine", "police case").
    private val englishRules = listOf(
        Rule(
            "\\botp\\b|\\bone time password\\b|\\bverification code\\b",
            "An OTP is being requested — a real bank or company never asks for an OTP on a call",
            40
        ),
        Rule(
            "\\bblock\\b|\\bblocked\\b|\\bfreeze\\b|\\bsuspend\\b|\\bclose\\b.*\\baccount\\b|\\burgent\\b|\\bimmediately\\b|\\bwithin\\b.*\\bhour\\b|\\b2 hours\\b|\\btoday itself\\b",
            "Urgency / threat — “account blocked” used to rush you",
            25
        ),
        Rule(
            "\\bdo not tell\\b|\\bdon.t tell\\b|\\bsecret\\b|\\bconfidential\\b|\\bdon.t inform\\b",
            "“Do not tell anyone” — isolation tactic",
            20
        ),
        Rule(
            "\\bpassword\\b|\\bpin\\b|\\bcard number\\b|\\bcvv\\b|\\bbank detail\\b|\\baccount number\\b",
            "Password, PIN, or card details are being requested",
            30
        ),
        Rule(
            "\\bprize\\b|\\bwon\\b|\\blottery\\b|\\bgift\\b|\\boffer\\b.*\\bexpire\\b|\\bclick\\b.*\\blink\\b|\\bdownload\\b.*\\bapp\\b|\\banydesk\\b|\\bteamviewer\\b",
            "Prize, link, or remote-access app — common scam pattern",
            25
        ),
        Rule(
            "\\bpolice\\b|\\barrest\\b|\\blegal\\b|\\bpolice case\\b|\\bcourt case\\b|\\bcase filed\\b|\\bfiled a case\\b|\\bpay a fine\\b|\\bpay\\b.*\\bfine\\b|\\bfine of\\b|\\bpenalty\\b",
            "Police / legal threat — fear tactic",
            20
        )
    )

    // Devanagari — output of the Shruti model (shruti.cact).
    private val hindiRules = listOf(
        Rule(
            "ओटीपी|वन टाइम पासवर्ड|सत्यापन कोड",
            "An OTP is being requested — a real bank never asks for an OTP on a call",
            40
        ),
        Rule(
            "ब्लॉक|बंद हो जाएगा|बंद हो जायेगा|फ्रीज़|तुरंत|अभी|2 घंटे|दो घंटे|आज ही|खाता बंद",
            "Urgency / threat — “account closing” used to rush you",
            25
        ),
        Rule(
            "किसी को मत बताना|मत बताना|गुप्त|किसी से मत कहना|सीक्रेट",
            "“Do not tell anyone” — isolation tactic, so you cannot ask for help",
            20
        ),
        Rule(
            "पासवर्ड|पिन|कार्ड नंबर|सीवीवी|बैंक डिटेल|खाता नंबर|एटीएम",
            "Password, PIN, or card details are being requested",
            30
        ),
        Rule(
            "इनाम|लॉटरी|जीत|ऑफर|लिंक पर क्लिक|क्लिक करो|ऐप डाउनलोड|एनीडेस्क|टीमव्यूअर",
            "Prize, link, or remote-access app — common scam pattern",
            25
        ),
        Rule(
            "पुलिस|गिरफ्तार|कानूनी|केस|जुर्माना|एफआईआर",
            "Police / legal threat — fear tactic",
            20
        )
    )

    // Roman Hinglish — only patterns that do NOT overlap the English set,
    // so one scam line is never double-counted.
    // Roman Hinglish: \b on single words (Devanagari rules above keep
    // no \b — Java's \b is ASCII-only and would break Devanagari
    // matching; those words are unambiguous on their own).
    private val hinglishRules = listOf(
        Rule(
            "\\bband ho jayega\\b|\\bband ho jaega\\b|\\bturant\\b|\\babhi\\b|\\bjaldi\\b|\\bdo ghante\\b",
            "Urgency / threat — “account will be closed” used to rush you",
            25
        ),
        Rule(
            "\\bkisi ko mat\\b|\\bmat batana\\b",
            "“Do not tell anyone” — isolation tactic",
            20
        ),
        Rule(
            "\\bkhata number\\b|\\bbank khata\\b",
            "Account details are being requested",
            30
        ),
        Rule(
            "\\binaam\\b|\\bjeet gaye\\b",
            "Prize lure — common scam pattern",
            25
        ),
        Rule(
            "\\bgiraftar\\b|\\bkanuni\\b|\\bjurmana\\b|\\bchallan\\b",
            "Legal threat — fear tactic",
            20
        )
    )

    // Negation cues: a demand rule (OTP / password / PIN) only fires
    // when the trigger is NOT negated in its own clause. "We will never
    // ask for your OTP", "I do not need any OTP" and "Do not share your
    // OTP" are a genuine caller warning you, not a scam demand — the old
    // engine scored all of them as scams. Only the demand rules are
    // negated: urgency ("blocked in 2 hours"), isolation ("do not tell
    // anyone") and legal-threat rules keep firing, because their
    // patterns are themselves the scam tactic.
    private val negationCues = listOf(
        "never", "do not", "don't", "does not", "doesn't",
        "did not", "didn't", "won't", "will not", "would not",
        "no need", "not ask", "not needed", "never ask",
        // Hindi / Hinglish cues for the Devanagari demand rules.
        "nahi", "nahin", "kabhi nahi", "mat "
    )

    // True when the match sits in a clause that negates the demand,
    // e.g. "we will never ask for your OTP". The clause is the text
    // between sentence boundaries around the match.
    private fun isNegatedDemand(text: String, matchStart: Int, matchEnd: Int): Boolean {
        val boundaries = listOf('.', '?', '!', ';', '\n')
        var clauseStart = 0
        for (b in boundaries) {
            val i = text.lastIndexOf(b, matchStart - 1)
            if (i > clauseStart) clauseStart = i + 1
        }
        var clauseEnd = text.length
        for (b in boundaries) {
            val i = text.indexOf(b, matchEnd)
            if (i in 0 until clauseEnd) clauseEnd = i
        }
        val clause = text.substring(clauseStart, clauseEnd).lowercase()
        return negationCues.any { it in clause }
    }

    private fun isDemandRule(rule: Rule): Boolean =
        "OTP" in rule.flag || "Password, PIN" in rule.flag

    fun analyze(text: String): Verdict {
        val t = text.lowercase()
        val flags = mutableListOf<String>()
        var score = 5
        for (rule in englishRules + hindiRules + hinglishRules) {
            val regex = Regex(rule.pattern)
            val fired = if (!isDemandRule(rule)) {
                regex.containsMatchIn(t)
            } else {
                // A demand fires only if at least one of its matches is
                // NOT negated in its own clause.
                regex.findAll(t).any { m ->
                    !isNegatedDemand(t, m.range.first, m.range.last + 1)
                }
            }
            if (fired) {
                if (!flags.contains(rule.flag)) {
                    flags.add(rule.flag)
                    score += rule.weight
                }
            }
        }
        if (score > 98) score = 98
        if (flags.isEmpty()) {
            return Verdict(
                type = "safe",
                title = "NO SCAM SIGNALS FOUND",
                score = "LOW RISK",
                sub = "No classic scam patterns found. Still: never share an OTP or password on a call.",
                flags = emptyList(),
                safe = listOf(
                    "No OTP or password demand",
                    "No urgency or threat",
                    "No isolation pressure"
                )
            )
        }
        // Score band: a single weak pattern (police threat alone = 25,
        // urgency alone = 30) is NOT a scam verdict — the old code showed
        // "SCAM SIGNALS FOUND — BE CAREFUL" at 25%, which misled the
        // user. Threshold 35: any demand (OTP 45, password 35) or any
        // two patterns is a scam; below that it is LOW RISK with the
        // weak signal named, and no warning fires (callers of
        // analyze() treat type == "scam" as the warning trigger).
        if (score < SCAM_THRESHOLD) {
            return Verdict(
                type = "safe",
                title = "LOW RISK — WEAK SIGNAL ONLY",
                score = "LOW RISK",
                sub = "Only a weak scam pattern matched ($score%). Stay alert — never share an OTP or password on a call.",
                flags = emptyList(),
                safe = flags.map { "Weak signal: $it" }
            )
        }
        return Verdict(
            type = "scam",
            title = "SCAM SIGNALS FOUND — BE CAREFUL",
            score = "$score% SCAM RISK",
            sub = "${flags.size} red flag(s) found. If the caller is asking for an OTP or password, hang up — this is almost certainly a scam.",
            flags = flags,
            safe = emptyList()
        )
    }
}
