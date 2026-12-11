package com.example

import com.example.model.Family
import com.example.p2p.InviteLinkCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteLinkCodecTest {

    @Test
    fun `buildInviteLink encodes parameters and parses back cleanly`() {
        val family = Family(
            id = "fam-1",
            name = "Casa Rossi & Co",
            inviteCode = "a7k9p2",
            ownerProfileId = "GIUL-9988AA"
        )
        val link = InviteLinkCodec.buildInviteLink(
            family = family,
            hostAddress = "192.168.1.55",
            port = 41234,
            ownerProfileId = "GIUL-9988AA"
        )
        assertTrue(link.startsWith("spesavicino://invite?"))

        val parsed = InviteLinkCodec.parse(link)
        assertNotNull(parsed)
        assertEquals("A7K9P2", parsed?.inviteCode)
        assertEquals("Casa Rossi & Co", parsed?.familyName)
        assertEquals("GIUL-9988AA", parsed?.ownerProfileId)
        assertEquals("192.168.1.55", parsed?.host)
        assertEquals(41234, parsed?.port)
    }

    @Test
    fun `parse extracts spesavicino link embedded in chat share text`() {
        val shareText = """
            Ciao! Unisciti alla nostra lista della spesa:
            spesavicino://invite?code=XY34ZT&name=Famiglia+Bianchi&pid=MARC-1234AB
            A presto!
        """.trimIndent()

        val parsed = InviteLinkCodec.parse(shareText)
        assertNotNull(parsed)
        assertEquals("XY34ZT", parsed?.inviteCode)
        assertEquals("Famiglia Bianchi", parsed?.familyName)
        assertEquals("MARC-1234AB", parsed?.ownerProfileId)
        assertNull(parsed?.host)
        assertNull(parsed?.port)
    }

    @Test
    fun `parse supports https link plain code and codice prefix`() {
        val httpsParsed = InviteLinkCodec.parse("https://spesavicino.app/invite?code=k9m2p4&name=Spesa")
        assertNotNull(httpsParsed)
        assertEquals("K9M2P4", httpsParsed?.inviteCode)
        assertEquals("Spesa", httpsParsed?.familyName)

        val plainParsed = InviteLinkCodec.parse("  ab78cd  ")
        assertNotNull(plainParsed)
        assertEquals("AB78CD", plainParsed?.inviteCode)

        val prefixedParsed = InviteLinkCodec.parse("Codice invito: qwe123")
        assertNotNull(prefixedParsed)
        assertEquals("QWE123", prefixedParsed?.inviteCode)
    }

    @Test
    fun `parse rejects blank or invalid inputs`() {
        assertNull(InviteLinkCodec.parse(""))
        assertNull(InviteLinkCodec.parse("   "))
        assertNull(InviteLinkCodec.parse("ab"))
        assertNull(InviteLinkCodec.parse("spesavicino://invite?name=SoloNome"))
        assertNull(InviteLinkCodec.parse("testo qualunque con parole lunghe"))
    }
}
