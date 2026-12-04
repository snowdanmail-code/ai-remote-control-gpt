package com.example.airemote

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class OneWinPreSeatJoinEvidenceTest {
    @Test fun upperVacancyBetweenSamplingPointsIsDetected() {
        // Icon-only greyscale patch (31x33) from the user's phone capture,
        // after resize to the same width the capture worker uses.
        val patch = java.util.Base64.getDecoder().decode(
            "LzpAPTs8PT5AQEFDREVGRkZFRURDQUA/Pj48PUI9Lj5BPDs7PD4+QEFDREZGR0dHRkZEREJBQD49PDs8PzpBOzk6Oz0+P0FCREVHR0hISEdHRUVDQUA+PTw7OTg8OTg5OTs8PT9BQ0VGR0dJSUlIR0ZGREJBPz07Ojk3ODU4OTk6PD4/QUNFRkhISUtKSUhGRkRCQT89Ozo5Nzc2Nzg4Oj0+P0FDRUZISElLSklIRkZEQ0E/PTs6OTc2NTY4ODo8Pj9BQ0VGSEhJS0pJSEZGRENBPz07Ojk3NjQ2Nzg7PD8/QUNFR0hJSUtKSUhGRkVCQT89Ozo5NzU0Njc4Ozw/P0FERUZISExWTklIRkZEQ0E/PTw6OTc2NTY5Ozw+P0FDREVFR0l4y4lLSEZGRUNAPz08Ojk3NzY4Ojs9P0BCQ0NFRUdKofu2UEhGRkVDQUA+PTo5Nzc3OTo7PT5AQEFCRERFSKP+t01HRkZFREFAPz47OTg4Nzg5OTs8Pj9BQUJCQ0ah/LVNR0ZGREJAPz89Ojk4ODU2ODg6Oz0+QEBBQEBDnfWwSkRDQkA+PTw8Ozk4NzU0NTc3OTk7PT8/REY/QpnsqUU/REM+PTw7Ojk3NzQzNDU3Nzk5Ozw8QXSQW0aZ4qxJUox+RTk5OTk4NzUzMjIyNDU3ODk5OUOk2LKNv9vHj6fWtEo7OTk4NzU0MjIxMTM0NjY3Nzg8bLvT09XW1tPVw3dAOjg4NzY0MzExMTEzMzU1Nzc2OT1pt9DOzs7Pu3VAOzk4NzY0MzIwMDAwMjI0NDY3NzY1Omitw8bFtHFAOTk4NzU0MzIxLy4wMDIyNDQ1Nzc2NTQ6YqG7rG07ODc3NjU1NDMyMS8uLS8wMTIyMzQ0NjY0NThZg2Q9Nzc2NDQ0MzIxMDAtLSwtLjAxMTEzMzU0MzMzNDw3NTU1NDMzMjIxMC8uLCwrKywuMDAvMDE3NTU2Njg4Njc2Njc2MDAwLy4tLSwsKiorKywsLS0yZHV2dnZ4eHV3dXV2ZzstLSwsKysqKikqKikqKisrM26CgICAgYB+gH59fnA7KysqKikpKCgpKiopKSkqKis0Ojo6Ojs6OTo5ODczLSsqKSkpKSgoKSoqKioqKSopKSopKSkrKysrKysrKioqKikpKSkoKCkqKyoqKioqKiorKioqKysrKysrKyoqKiopKSoqKSgvKysrKyssKywrKyoqKisrKysrKysrKysrKiosKyssSS4sKysrKywsKysrKysrKysrKysrKyssLCsrLCwtP1JDLywrKiorLCsrKysrKysrKysrKysrLCwsLCwuPU5DTUMyKykpKisqKisrKysrKysrKysrKywsLCswQE5I")
        val width = 354
        val height = 766
        val pixels = IntArray(width * height) { 0xff383838.toInt() }
        for (i in patch.indices) {
            val gray = patch[i].toInt() and 255
            pixels[(121 + i / 31) * width + 161 + i % 31] =
                0xff000000.toInt() or (gray * 0x010101)
        }
        val markers = OneWinFreeSeatArrowDetector.detect(pixels, width, height)
        val top = markers.single { it.bounds.centerX() in 485..510 &&
            it.bounds.centerY() in 170..190 }
        assertNotNull(OneWinVacantSeatGeometry.slotFor(top))
        val agreement = OneWinFreeSeatAgreement()
        val frame = OcrFrameTicket(1, 1, 1000, "example.virtual.lobby", 1)
        assertTrue(agreement.observe(frame, markers).isEmpty())
        assertNotNull(OneWinVacantSeatGeometry.choose(
            agreement.observe(frame.copy(frameSequence = 2, capturedAtMs = 1500), markers)))
    }

    private fun line(text: String, x: Int, y: Int, width: Int = 260,
                     height: Int = 24) = PositionedOcrLine(
        text, NormalizedTextBox(x, y, x + width, y + height))

    private fun buyInLines(): List<PositionedOcrLine> = listOf(
        line("Бай-Ин", 45, 58),
        line("Тип игры: Холдем NL 0.02 $/0.04 $", 50, 127, 880),
        line("Доступно средств: 60.36 $", 50, 176, 880),
        line("С вашего счета будет списано: 1.60 $", 50, 232, 900),
        line("Мин 1.60 $", 60, 308, 260),
        line("1.60 $", 420, 308, 170),
        line("Макс 4 $", 740, 308, 230),
        line("Авто бай-ин и авто ребай", 60, 446, 840),
        line("Ок", 465, 945, 72)
    )

    @Test fun splitRussianEnglishScreenAtEightyHundredthsIsRecognized() {
        // Coordinates and numeric values from the reported portrait screen.
        // Test synthetic positioned text, not a live financial transaction.
        val lines = listOf(
            line("Бай-Ин", 44, 64, 140),
            line("STOP", 850, 108, 100),
            line("Тип игры:", 114, 132, 170),
            line("Холдем NL 0.01 $/0.02", 505, 132, 350),
            line("Доступно", 114, 183, 155),
            line("средств:", 276, 183, 160),
            line("59.86 $", 505, 183, 120),
            line("С вашего счета", 115, 230, 255),
            line("будет списано:", 380, 230, 206),
            line("0.80 $", 610, 230, 120),
            line("Мин 0.80 $", 80, 305, 170),
            line("Amount 0.80 $", 360, 305, 244),
            line("Макс 2 $", 760, 305, 155),
            line("Авто бай-ин и авто ребай", 300, 450, 415),
            line("Оk", 475, 946, 50)
        )
        val reading = OneWinBuyInDialogParser.read(lines)
        assertEquals(reading.reason, OneWinBuyInReadingStatus.VERIFIED, reading.status)
        assertEquals(80L, reading.minimumCents)
        assertEquals(80L, reading.inputCents)
        assertEquals(80L, reading.debitCents)
        assertEquals(2L, reading.bigBlindCents)
        val gate = OneWinBuyInAgreement()
        val first = OcrFrameTicket(1L, 1L, 1000L, "example.virtual.lobby", 1L)
        assertNull(gate.observe(first, reading))
        val second = gate.observe(first.copy(frameSequence = 2L, capturedAtMs = 2400L), reading)
        assertEquals(OneWinMinBuyInStep.PRESS_OK,
            OneWinMinimumBuyInPolicy.evaluate(second, OneWinCashTableLimits(2L,80L), false).step)
        val mismatch = OneWinBuyInDialogParser.read(lines.map {
            if (it.text == "Amount 0.80 $") it.copy(text = "Amount 0.90 $") else it
        })
        assertEquals(OneWinBuyInReadingStatus.INCOMPLETE, mismatch.status)
        assertTrue(mismatch.reason.contains("списание не равно Amount"))
    }

    @Test fun decorativeSymbolsDoNotChangeBuyInAmounts() {
        val original = OneWinBuyInDialogParser.read(buyInLines())
        for (glyph in listOf("", "€", "₽", "₴")) {
            val lines = buyInLines().map { it.copy(text = it.text.replace("$", glyph)) }
            assertEquals(original, OneWinBuyInDialogParser.read(lines))
        }
    }

    @Test fun parsesThreeDifferentAmountsWithoutConfusingBlindBankrollAndDebit() {
        val d = OneWinBuyInDialogParser.read(buyInLines())
        assertEquals(OneWinBuyInReadingStatus.VERIFIED, d.status)
        assertEquals(2L, d.smallBlindCents)
        assertEquals(4L, d.bigBlindCents)
        assertEquals(6_036L, d.availableCents)
        assertEquals(160L, d.debitCents)
        assertEquals(160L, d.minimumCents)
        assertEquals(400L, d.maximumCents)
        assertEquals(160L, d.inputCents)
        assertNotNull(d.okBox)
        assertTrue(d.autoRebuyControlVisible)
        assertTrue(d.withinLimits(OneWinCashTableLimits(4L, 160L)))
        assertFalse(d.withinLimits(OneWinCashTableLimits(3L, 160L)))
        assertFalse(d.withinLimits(OneWinCashTableLimits(4L, 100L)))
    }

    @Test fun splitOcrButtonLabelsStillRequireUniqueAmounts() {
        val labels = buyInLines().filterNot {
            it.text == "Мин 1.60 $" || it.text == "Макс 4 $"
        } + listOf(
            line("Мин", 60, 308, 90),
            line("1.60 $", 160, 308, 130),
            line("Макс", 740, 308, 90),
            line("4 $", 835, 308, 100)
        )
        val result = OneWinBuyInDialogParser.read(labels)
        assertEquals(OneWinBuyInReadingStatus.VERIFIED, result.status)
        assertEquals(160L, result.minimumCents)
        assertEquals(400L, result.maximumCents)
        assertEquals(160L, result.debitCents)
        assertEquals(160L, result.inputCents)
        assertEquals(6_036L, result.availableCents)
    }

    @Test fun russianMinimumAndMaximumLabelsMatchWordsOnly() {
        val lines = buyInLines()
        val punctuation = lines.map { it.copy(text = it.text.replace("Мин ", "Мин: ")
            .replace("Макс ", "Макс. ")) }
        assertEquals(OneWinBuyInReadingStatus.VERIFIED,
            OneWinBuyInDialogParser.read(punctuation).status)
        val lookalikes = lines.map { it.copy(text = it.text.replace("Мин ", "Минуты ")
            .replace("Макс ", "МаксимумЛимита ")) }
        assertEquals(OneWinBuyInReadingStatus.INCOMPLETE,
            OneWinBuyInDialogParser.read(lookalikes).status)
    }

    @Test fun rechecksUnreadableOrUnexpectedBuyInInsteadOfAssumingApproved() {
        val raw = buyInLines()
        assertEquals(OneWinBuyInReadingStatus.NOT_DIALOG,
            OneWinBuyInDialogParser.read(raw.filterNot { it.text == "Бай-Ин" }).status)
        assertEquals(OneWinBuyInReadingStatus.INCOMPLETE,
            OneWinBuyInDialogParser.read(raw.filterNot { it.text == "Ок" }).status)
        assertEquals(OneWinBuyInReadingStatus.INCOMPLETE,
            OneWinBuyInDialogParser.read(raw.map {
                if (it.text == "1.60 $") it.copy(text = "2.00 $") else it
            }).status)
        assertEquals(OneWinBuyInReadingStatus.INCOMPLETE,
            OneWinBuyInDialogParser.read(raw.map {
                if (it.text.contains("Холдем")) it.copy(text = "Омаха PL 0.02 $/0.04 $")
                else it
            }).status)
        assertEquals(OneWinBuyInReadingStatus.INCOMPLETE,
            OneWinBuyInDialogParser.read(raw.filterNot { it.text.startsWith("Макс") }).status)
    }

    @Test fun smallOcrBoxJitterStillAllowsTwoFrameMinimumButNotChangedSums() {
        val first = OneWinBuyInDialogParser.read(buyInLines())
        val withShift = first.copy(
            okBox = first.okBox?.let {
                it.copy(left = it.left + 4, right = it.right + 4)
            },
            minButtonBox = first.minButtonBox?.let {
                it.copy(left = it.left + 3, right = it.right + 3)
            })
        val agree = OneWinBuyInAgreement()
        val t1 = OcrFrameTicket(6L, 11L, 2000L, "com.example.game", 5L)
        assertNull(agree.observe(t1, first))
        assertNotNull(agree.observe(t1.copy(
            frameSequence = 12L, capturedAtMs = 3300L), withShift))

        val changed = withShift.copy(debitCents = 240L)
        assertNull(agree.observe(t1.copy(
            frameSequence = 13L, capturedAtMs = 4500L), changed))
    }

    @Test fun partiallyClosedBuyInPreservesProofOnlyWithoutAnAmountChange() {
        val verified = OneWinBuyInDialogParser.read(buyInLines())
        val partial = verified.copy(status = OneWinBuyInReadingStatus.INCOMPLETE,
            availableCents = null, okBox = null)

        assertTrue(partial.compatibleWithVerifiedAmounts(verified))
        assertFalse(partial.copy(inputCents = 999L).compatibleWithVerifiedAmounts(verified))
        assertFalse(partial.copy(debitCents = 999L).compatibleWithVerifiedAmounts(verified))
        assertFalse(partial.copy(bigBlindCents = 999L).compatibleWithVerifiedAmounts(verified))
        assertFalse(partial.copy(status = OneWinBuyInReadingStatus.NOT_DIALOG)
            .compatibleWithVerifiedAmounts(verified))
    }

    @Test fun secondIndependentOcrFrameMustAgreeOnTheSameBuyIn() {
        val gate = OneWinBuyInAgreement()
        val r = OneWinBuyInDialogParser.read(buyInLines())
        val t1 = OcrFrameTicket(4, 1, 1000, "com.example.game", 2)
        assertNull(gate.observe(t1, r))
        assertNotNull(gate.observe(t1.copy(frameSequence=2, capturedAtMs=2400),r))
        assertNull(gate.observe(t1.copy(frameSequence=3, capturedAtMs=3500,
            windowGeneration=3),r))
        assertNull(gate.observe(t1.copy(frameSequence=4, capturedAtMs=4900,
            windowGeneration=3),r.copy(inputCents=300)))
    }

    private fun arrowPixels(vararg points: Pair<Int,Int>): IntArray {
        val w = 354
        val h = 768
        val image = IntArray(w*h) { 0xff303037.toInt() }
        // Independent small icon-only fixture: contains NO screenshots or player data.
        val raw = Base64.getDecoder().decode(
            "Oz1CRUVIS0xMSUdESj5BO0NEREhNTkhMSklFSEBAO0FERkdKUExNTUlDRUI8O0FEREVNSkpMTUVDRUI8OT9CREJFaq5bRkVBQ0A6OD5BP0NGh/9zPUhAQj85ODw/Oz9Gg/huOkZAQD05Njs9PkxQf+VrWkw5Pjs3NDg7OXqnq96ZuV0/PDk1MTY4OUaj28PQmDc7OTYyMDQ2NjREj8SKPDk0NzUwLzMzNTQtOk09NDIxNTMuLTAwNEdXU1BRWEkvMzAtKy0sN2J2cXdxb2Q6MC4sKSopKy8wMC8vOC8pLSwrJywoJikqLC0sKyssLikoKSssKioqKywpLS4sKioxNDImJSoqKiktLSsoKDFDO0M1LCwqKSgsJyguO0BJPVBGPzkzMDA3OjxHUkpG")
        for ((cx,cy) in points) {
            for (row in 0 until 20) for (col in 0 until 15) {
                val x = cx - 13 + ((col * 2 + 1) * 27 / 30)
                val y = cy - 15 + ((row * 2 + 1) * 36 / 40)
                val bright = raw[row * 15 + col].toInt() and 255
                image[y*w+x] = (0xff000000L or
                    (bright.toLong() shl 16) or (bright.toLong() shl 8) or
                    bright.toLong()).toInt()
            }
        }
        return image
    }

    @Test fun findsOneOrTwoVacanciesRegardlessOfTheirLocation() {
        val one = OneWinFreeSeatArrowDetector.detect(
            arrowPixels(47 to 292),354,768)
        assertEquals(1, one.size)
        val two = OneWinFreeSeatArrowDetector.detect(
            arrowPixels(47 to 292,177 to 138),354,768)
        assertEquals(2, two.size)
        assertTrue(two.any { it.bounds.centerX() in 100..175 &&
            it.bounds.centerY() in 330..430 })
        assertTrue(two.any { it.bounds.centerX() in 465..530 &&
            it.bounds.centerY() in 150..220 })
    }

    @Test fun iconLocationIsNotHeroUntilSeatingIsIndependentlyConfirmed() {
        val arrows = OneWinFreeSeatArrowDetector.detect(
            arrowPixels(47 to 292,177 to 138),354,768)
        val gate = OneWinFreeSeatAgreement()
        val t1 = OcrFrameTicket(3,1,1000,"com.example.game",1)
        assertTrue(gate.observe(t1,arrows).isEmpty())
        assertEquals(2, gate.observe(t1.copy(frameSequence=2,
            capturedAtMs=2400),arrows).size)
        assertTrue(gate.observe(t1.copy(frameSequence=3,
            capturedAtMs=3800,windowGeneration=2),arrows).isEmpty())
        assertTrue(gate.observe(t1.copy(frameSequence=4,
            capturedAtMs=5200,windowGeneration=2),emptyList()).isEmpty())
    }
}
