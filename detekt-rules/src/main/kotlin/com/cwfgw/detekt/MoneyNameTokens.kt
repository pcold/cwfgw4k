package com.cwfgw.detekt

/** These words are money, and a score, a latency, or a count is not. */
internal val MONEY_NAME_TOKENS: Set<String> =
    setOf("amount", "allocation", "contribution", "fee", "money", "premium", "price")
