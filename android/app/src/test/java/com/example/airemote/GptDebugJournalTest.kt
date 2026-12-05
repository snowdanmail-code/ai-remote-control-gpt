package com.example.airemote
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
class GptDebugJournalTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun boundedJournalDoesNotStoreInvalidReplyOrCredentialLookingInput() {
        val dir=folder.newFolder()
        val j=GptDebugJournal(dir,4096)
        val prompt="NLHE chip units "+ "x".repeat(1300)
        val valid="""{"schema":"t043.gpt.decision.v1","action":"CHECK","amount_chips":null}"""
        j.record(prompt,valid,10)
        j.record(prompt,"Bearer SECRET_TOKEN",11)
        j.record("NLHE chip units access_token SECRET_INPUT",valid,12)
        val text=dir.listFiles()!!.joinToString("") { it.readText() }
        assertTrue(text.contains("CHECK")); assertTrue(text.contains("NON_SCHEMA_REPLY_OMITTED"))
        assertFalse(text.contains("SECRET_TOKEN")); assertFalse(text.contains("SECRET_INPUT"))
        repeat(20){ j.record(prompt,valid,20L+it) }
        assertEquals(2,dir.listFiles()!!.size)
        assertTrue(dir.listFiles()!!.all { it.length() <= 4096 })
        j.clear(); assertTrue(dir.listFiles()!!.isEmpty())
    }
}
