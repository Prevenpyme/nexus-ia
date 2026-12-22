package com.nexusia.mobile

import com.nexusia.mobile.data.security.QrPairingParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase12QrPairingTest {

    @Test
    fun `QrPairingParser acepta QR valido de Nexus IA Windows`() {
        val raw = """{"v":1,"url":"https://mi-pc.tailnet.ts.net/","code":"abcdef1234567890abcdef1234567890","transport":"standalone"}"""
        val res = QrPairingParser.parse(raw)
        assertTrue(res.isSuccess)
        val p = res.getOrThrow()
        assertEquals("https://mi-pc.tailnet.ts.net", p.url)
        assertEquals("abcdef1234567890abcdef1234567890", p.code)
        assertEquals("standalone", p.transport)
    }

    @Test
    fun `QrPairingParser rechaza HTTP en claro y credenciales en URL`() {
        val httpRaw = """{"v":1,"url":"http://mi-pc.tailnet.ts.net","code":"abcdef1234567890abcdef1234567890"}"""
        assertTrue(QrPairingParser.parse(httpRaw).isFailure)

        val credRaw = """{"v":1,"url":"https://user:pass@mi-pc.tailnet.ts.net","code":"abcdef1234567890abcdef1234567890"}"""
        assertTrue(QrPairingParser.parse(credRaw).isFailure)

        val badCode = """{"v":1,"url":"https://mi-pc.tailnet.ts.net","code":"corto"}"""
        assertTrue(QrPairingParser.parse(badCode).isFailure)
    }
}
