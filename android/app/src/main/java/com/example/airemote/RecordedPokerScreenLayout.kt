package com.example.airemote

/** Portrait six-seat geometry measured on the 1080x2340 November recording. */
internal object RecordedPokerScreenLayout {
    private val handNumber = Regex("""^#\s*([0-9]{6,15})$""")

    fun handId(lines: List<PositionedOcrLine>): String? =
        lines.asSequence().filter { it.box.valid() && it.box.left in 15..85 &&
            it.box.right in 130..245 && it.box.centerY() in 95..130 }
            .mapNotNull { handNumber.matchEntire(it.text.trim())?.groupValues?.get(1) }
            .singleOrNull()

    fun calibrated(frame: FrameInfo, ticket: OcrFrameTicket,
                   lines: List<PositionedOcrLine>): RealFrameCalibration? {
        if (frame.width < 320 || frame.height < 320 ||
            kotlin.math.abs(frame.width.toLong() * 2340L - frame.height.toLong() * 1080L) >
                3L * frame.height || handId(lines) == null) return null
        fun zone(role: RealFieldRole, l: Int, t: Int, r: Int, b: Int, seat: Int? = null) =
            RealFrameZone(role, NormalizedTextBox(l, t, r, b), seat)
        val zones = listOf(
            zone(RealFieldRole.SEAT_ACTION, 392, 216, 610, 254, 0),
            zone(RealFieldRole.SEAT_ACTION, 44, 328, 258, 367, 1),
            zone(RealFieldRole.SEAT_ACTION, 738, 328, 956, 367, 2),
            zone(RealFieldRole.SEAT_ACTION, 738, 548, 956, 585, 3),
            zone(RealFieldRole.SEAT_ACTION, 286, 798, 502, 836, 4),
            zone(RealFieldRole.SEAT_ACTION, 44, 548, 258, 585, 5),
            zone(RealFieldRole.SEAT_NAME, 397, 228, 602, 249, 0),
            zone(RealFieldRole.SEAT_NAME, 42, 344, 257, 362, 1),
            zone(RealFieldRole.SEAT_NAME, 734, 344, 956, 362, 2),
            zone(RealFieldRole.SEAT_NAME, 734, 558, 956, 578, 3),
            zone(RealFieldRole.SEAT_NAME, 42, 558, 257, 578, 5),
            zone(RealFieldRole.SEAT_STACK, 418, 253, 594, 279, 0),
            zone(RealFieldRole.SEAT_STACK, 76, 366, 242, 392, 1),
            zone(RealFieldRole.SEAT_STACK, 756, 366, 928, 392, 2),
            zone(RealFieldRole.SEAT_STACK, 755, 582, 928, 610, 3),
            zone(RealFieldRole.SEAT_STACK, 308, 837, 492, 865, 4),
            zone(RealFieldRole.SEAT_STACK, 76, 582, 242, 610, 5),
            zone(RealFieldRole.SEAT_CONTRIBUTION, 413, 291, 574, 328, 0),
            zone(RealFieldRole.SEAT_CONTRIBUTION, 260, 375, 382, 413, 1),
            zone(RealFieldRole.SEAT_CONTRIBUTION, 601, 375, 731, 413, 2),
            zone(RealFieldRole.SEAT_CONTRIBUTION, 596, 510, 733, 548, 3),
            zone(RealFieldRole.SEAT_CONTRIBUTION, 412, 613, 551, 643, 4),
            zone(RealFieldRole.SEAT_CONTRIBUTION, 281, 510, 411, 548, 5),
            zone(RealFieldRole.SEAT_DEALER, 544, 285, 630, 324, 0),
            zone(RealFieldRole.SEAT_DEALER, 259, 357, 330, 394, 1),
            zone(RealFieldRole.SEAT_DEALER, 661, 357, 741, 394, 2),
            zone(RealFieldRole.SEAT_DEALER, 680, 539, 746, 577, 3),
            zone(RealFieldRole.SEAT_DEALER, 453, 696, 546, 741, 4),
            zone(RealFieldRole.SEAT_DEALER, 259, 539, 330, 577, 5),
            zone(RealFieldRole.SEAT_CARD_BACK, 552, 171, 655, 216, 0),
            zone(RealFieldRole.SEAT_CARD_BACK, 194, 284, 275, 326, 1),
            zone(RealFieldRole.SEAT_CARD_BACK, 710, 284, 793, 326, 2),
            zone(RealFieldRole.SEAT_CARD_BACK, 710, 514, 799, 559, 3),
            zone(RealFieldRole.SEAT_CARD_BACK, 490, 659, 605, 729, 4),
            zone(RealFieldRole.SEAT_CARD_BACK, 194, 514, 280, 559, 5),
            zone(RealFieldRole.POT, 439, 433, 565, 460),
            zone(RealFieldRole.TIMER, 768, 869, 854, 913),
            zone(RealFieldRole.HERO_FOLD, 19, 942, 331, 990),
            zone(RealFieldRole.HERO_CHECK_CALL, 344, 942, 656, 990),
            zone(RealFieldRole.HERO_BET_RAISE, 671, 942, 982, 990)
        )
        return RealFrameCalibration("1win-portrait-2026-11", ticket.sourcePackage,
            frame.width, frame.height, zones).takeIf { it.valid() }
    }
}
