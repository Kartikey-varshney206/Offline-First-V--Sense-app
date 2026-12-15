package com.vsense.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentParserTest {
    private val p = IntentParser("hey v-sense, v-sense, hey rubix, rubix")

    @Test fun guardianMessageWithRubix() {
        val i = p.parse("Rubix please notify my guardian with this message I am lost near the bus stop")
        assertEquals("i am lost near the bus stop", (i as NotifyGuardianIntent).message)
    }

    @Test fun guardianMessageHeyVSense() {
        val i = p.parse("Hey V-Sense, notify my guardian saying I will be late")
        assertEquals("i will be late", (i as NotifyGuardianIntent).message)
    }

    @Test fun whatsapp() {
        val i = p.parse("Can you please message Mom on WhatsApp saying I reached home") as WhatsAppIntent
        assertEquals("mom", i.contact)
        assertEquals("i reached home", i.message)
    }

    @Test fun mapGoTo() {
        assertEquals("india gate delhi", (p.parse("go to India Gate Delhi") as MapGoToIntent).place)
    }

    @Test fun whereChair() {
        assertEquals("chair", (p.parse("where was the chair") as WhereIntent).obj)
    }

    @Test fun wakeRequired() {
        assertTrue(p.parse("notify my guardian hi", requireWake = true) is UnknownIntent)
    }

    @Test fun sos() {
        assertTrue(p.parse("rubix emergency") is SosIntent)
        assertEquals(SosIntent, p.parse("Hey Rubix, I fell!", requireWake = true))
    }

    @Test fun faceRecognitionUsesDedicatedLocalIntent() {
        assertEquals(RecognizeFaceIntent, p.parse("Hey Rubix, who is in front of me?", requireWake = true))
        assertEquals(RecognizeFaceIntent, p.parse("Recognize a face."))
        assertEquals(FaceSettingsIntent, p.parse("Open known faces"))
    }

    @Test fun sendGuardianMessageWithAndWithoutDictation() {
        assertEquals(DictateGuardianIntent, p.parse("Send a message to my guardian."))
        assertEquals(NotifyGuardianIntent("i need help"), p.parse("Send a message to my guardian saying I need help"))
    }

    @Test fun politeDescriptionWithOrWithoutWakeWord() {
        assertEquals(DescribeIntent, p.parse("Can you please describe?"))
        assertEquals(DescribeIntent, p.parse("Can you please describe the scene?"))
        assertEquals(DescribeIntent, p.parse("Rubix, can you please describe?", requireWake = true))
    }
}
